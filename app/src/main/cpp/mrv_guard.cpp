#include <jni.h>
#include <array>
#include <algorithm>
#include <mutex>
#include <cerrno>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <fcntl.h>
#include <unistd.h>

namespace {
bool read_random(uint8_t* out, size_t size) {
    int fd = open("/dev/urandom", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return false;
    size_t offset = 0;
    while (offset < size) {
        ssize_t count = read(fd, out + offset, size - offset);
        if (count <= 0) {
            if (count < 0 && errno == EINTR) continue;
            close(fd);
            return false;
        }
        offset += static_cast<size_t>(count);
    }
    close(fd);
    return true;
}

bool has_expected_signer(JNIEnv* env, jobject context) {
    jclass context_cls = env->GetObjectClass(context);
    jmethodID get_pm = env->GetMethodID(context_cls, "getPackageManager",
            "()Landroid/content/pm/PackageManager;");
    jmethodID get_name = env->GetMethodID(context_cls, "getPackageName", "()Ljava/lang/String;");
    if (!get_pm || !get_name || env->ExceptionCheck()) return false;
    jobject pm = env->CallObjectMethod(context, get_pm);
    jstring name = static_cast<jstring>(env->CallObjectMethod(context, get_name));
    if (env->ExceptionCheck() || !pm || !name) return false;

    jclass version_cls = env->FindClass("android/os/Build$VERSION");
    jfieldID sdk_field = env->GetStaticFieldID(version_cls, "SDK_INT", "I");
    jint sdk = env->GetStaticIntField(version_cls, sdk_field);
    jclass pm_cls = env->GetObjectClass(pm);
    jmethodID get_info = env->GetMethodID(pm_cls, "getPackageInfo",
            "(Ljava/lang/String;I)Landroid/content/pm/PackageInfo;");
    jobject info = env->CallObjectMethod(pm, get_info, name,
            sdk >= 28 ? 0x08000000 : 0x00000040);
    if (env->ExceptionCheck() || !info) return false;
    jclass info_cls = env->GetObjectClass(info);
    jobjectArray signatures = nullptr;
    if (sdk >= 28) {
        jfieldID field = env->GetFieldID(info_cls, "signingInfo",
                "Landroid/content/pm/SigningInfo;");
        jobject signing = env->GetObjectField(info, field);
        if (!signing || env->ExceptionCheck()) return false;
        jclass signing_cls = env->GetObjectClass(signing);
        jmethodID multiple = env->GetMethodID(signing_cls, "hasMultipleSigners", "()Z");
        jmethodID current = env->GetMethodID(signing_cls, "getApkContentsSigners",
                "()[Landroid/content/pm/Signature;");
        if (!multiple || !current || env->CallBooleanMethod(signing, multiple)) return false;
        signatures = static_cast<jobjectArray>(env->CallObjectMethod(signing, current));
    } else {
        jfieldID field = env->GetFieldID(info_cls, "signatures",
                "[Landroid/content/pm/Signature;");
        signatures = static_cast<jobjectArray>(env->GetObjectField(info, field));
    }
    if (!signatures || env->ExceptionCheck() || env->GetArrayLength(signatures) != 1) return false;
    jobject signature = env->GetObjectArrayElement(signatures, 0);
    jclass sig_cls = env->FindClass("android/content/pm/Signature");
    jmethodID to_bytes = env->GetMethodID(sig_cls, "toByteArray", "()[B");
    auto bytes = static_cast<jbyteArray>(env->CallObjectMethod(signature, to_bytes));
    if (!bytes || env->ExceptionCheck()) return false;

    jclass md_cls = env->FindClass("java/security/MessageDigest");
    jmethodID get_instance = env->GetStaticMethodID(md_cls, "getInstance",
            "(Ljava/lang/String;)Ljava/security/MessageDigest;");
    jobject md = env->CallStaticObjectMethod(md_cls, get_instance, env->NewStringUTF("SHA-256"));
    jmethodID digest = env->GetMethodID(md_cls, "digest", "([B)[B");
    auto hash = static_cast<jbyteArray>(env->CallObjectMethod(md, digest, bytes));
    if (!hash || env->ExceptionCheck() || env->GetArrayLength(hash) != 32) return false;
    jbyte raw[32];
    env->GetByteArrayRegion(hash, 0, 32, raw);
    constexpr char hex[] = "0123456789ABCDEF";
    constexpr char expected[] = "C3CEC28612A951F18A0016CD193B5CAD5404905712EE0A4BFC593FDFE0E83281";
    char actual[65];
    for (int i = 0; i < 32; ++i) {
        unsigned char v = static_cast<unsigned char>(raw[i]);
        actual[i * 2] = hex[v >> 4];
        actual[i * 2 + 1] = hex[v & 15];
    }
    actual[64] = 0;
    return std::memcmp(actual, expected, 64) == 0;
}


struct Session {
    std::array<uint8_t, 16> handle{};
    std::array<uint8_t, 3> route{};
    std::array<uint8_t, 32> nonce{};
    std::string grant;
    int cursor = 0;
    bool active = false;
};
std::mutex session_mutex;
Session session;

bool same_handle(JNIEnv* env, jbyteArray value) {
    if (!value || env->GetArrayLength(value) != 16 || !session.active) return false;
    jbyte raw[16];
    env->GetByteArrayRegion(value, 0, 16, raw);
    unsigned int diff = 0;
    for (int i = 0; i < 16; ++i) diff |=
            static_cast<unsigned char>(raw[i]) ^ session.handle[static_cast<size_t>(i)];
    return diff == 0;
}
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_goblinmini_kinozalclient_NativePlusGuard_beginSession(
        JNIEnv* env, jclass, jobject context, jstring grant_digest) {
    if (!context || !grant_digest || !has_expected_signer(env, context)) return nullptr;
    const char* grant = env->GetStringUTFChars(grant_digest, nullptr);
    if (!grant) return nullptr;
    std::lock_guard<std::mutex> lock(session_mutex);
    Session fresh;
    if (!read_random(fresh.handle.data(), fresh.handle.size()) ||
        !read_random(fresh.nonce.data(), fresh.nonce.size())) {
        env->ReleaseStringUTFChars(grant_digest, grant);
        return nullptr;
    }
    fresh.grant.assign(grant);
    env->ReleaseStringUTFChars(grant_digest, grant);
    fresh.route = {0, 1, 2};
    uint8_t shuffle[2] = {};
    if (!read_random(shuffle, sizeof(shuffle))) return nullptr;
    if (shuffle[0] & 1) std::swap(fresh.route[0], fresh.route[1]);
    if (shuffle[1] & 1) std::swap(fresh.route[1], fresh.route[2]);
    if (shuffle[0] & 2) std::swap(fresh.route[0], fresh.route[2]);
    fresh.active = true;
    session = fresh;
    jbyteArray result = env->NewByteArray(16);
    env->SetByteArrayRegion(result, 0, 16, reinterpret_cast<const jbyte*>(fresh.handle.data()));
    return result;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_goblinmini_kinozalclient_NativePlusGuard_nextRoute(JNIEnv* env, jclass, jbyteArray handle) {
    std::lock_guard<std::mutex> lock(session_mutex);
    if (!same_handle(env, handle) || session.cursor >= 3) return -1;
    return static_cast<jint>(session.route[static_cast<size_t>(session.cursor)]);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_goblinmini_kinozalclient_NativePlusGuard_verifyRoute(
        JNIEnv* env, jclass, jobject context, jbyteArray handle, jint route) {
    std::lock_guard<std::mutex> lock(session_mutex);
    if (!context || !same_handle(env, handle) || session.cursor >= 3 ||
        route < 0 || route > 2 ||
        session.route[static_cast<size_t>(session.cursor)] != static_cast<uint8_t>(route) ||
        !has_expected_signer(env, context)) return JNI_FALSE;
    // Each stage consumes fresh process-local nonce material and is strictly one-shot.
    volatile uint8_t fold = 0;
    for (size_t i = 0; i < session.nonce.size(); ++i)
        fold = static_cast<uint8_t>(fold ^ session.nonce[i] ^ static_cast<uint8_t>(route + i));
    if (fold == 0xFF) return JNI_FALSE;
    ++session.cursor;
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_goblinmini_kinozalclient_NativePlusGuard_finishSession(
        JNIEnv* env, jclass, jobject context, jbyteArray handle, jstring grant_digest) {
    if (!context || !grant_digest) return JNI_FALSE;
    const char* grant = env->GetStringUTFChars(grant_digest, nullptr);
    if (!grant) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(session_mutex);
    bool valid = same_handle(env, handle) && session.cursor == 3 &&
            session.grant == grant && has_expected_signer(env, context);
    env->ReleaseStringUTFChars(grant_digest, grant);
    session.active = false;
    session.grant.clear();
    std::fill(session.nonce.begin(), session.nonce.end(), 0);
    return valid ? JNI_TRUE : JNI_FALSE;
}
