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
int native_failure = 0;

bool clear_exception(JNIEnv* env) {
    if (!env->ExceptionCheck()) return false;
    env->ExceptionClear();
    return true;
}

void fail(int code) { native_failure = code; }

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
    native_failure = 0;
    jclass context_cls = env->GetObjectClass(context);
    if (clear_exception(env) || !context_cls) { fail(1); return false; }
    jmethodID get_pm = env->GetMethodID(context_cls, "getPackageManager",
            "()Landroid/content/pm/PackageManager;");
    jmethodID get_name = env->GetMethodID(context_cls, "getPackageName", "()Ljava/lang/String;");
    if (clear_exception(env) || !get_pm || !get_name) { fail(2); return false; }
    jobject pm = env->CallObjectMethod(context, get_pm);
    if (clear_exception(env) || !pm) { fail(3); return false; }
    jstring name = static_cast<jstring>(env->CallObjectMethod(context, get_name));
    if (clear_exception(env) || !name) { fail(4); return false; }
    jclass version_cls = env->FindClass("android/os/Build$VERSION");
    if (clear_exception(env) || !version_cls) { fail(5); return false; }
    jfieldID sdk_field = env->GetStaticFieldID(version_cls, "SDK_INT", "I");
    if (clear_exception(env) || !sdk_field) { fail(6); return false; }
    jint sdk = env->GetStaticIntField(version_cls, sdk_field);
    if (clear_exception(env)) { fail(7); return false; }
    jclass pm_cls = env->GetObjectClass(pm);
    if (clear_exception(env) || !pm_cls) { fail(8); return false; }
    jmethodID get_info = env->GetMethodID(pm_cls, "getPackageInfo",
            "(Ljava/lang/String;I)Landroid/content/pm/PackageInfo;");
    if (clear_exception(env) || !get_info) { fail(9); return false; }
    jobject info = env->CallObjectMethod(pm, get_info, name,
            sdk >= 28 ? 0x08000000 : 0x00000040);
    if (clear_exception(env) || !info) { fail(10); return false; }
    jclass info_cls = env->GetObjectClass(info);
    jobjectArray signatures = nullptr;
    if (sdk >= 28) {
        jfieldID field = env->GetFieldID(info_cls, "signingInfo",
                "Landroid/content/pm/SigningInfo;");
        if (clear_exception(env) || !field) { fail(11); return false; }
        jobject signing = env->GetObjectField(info, field);
        if (clear_exception(env) || !signing) { fail(12); return false; }
        jclass signing_cls = env->GetObjectClass(signing);
        if (clear_exception(env) || !signing_cls) { fail(13); return false; }
        jmethodID multiple = env->GetMethodID(signing_cls, "hasMultipleSigners", "()Z");
        if (clear_exception(env) || !multiple) { fail(14); return false; }
        jmethodID current = env->GetMethodID(signing_cls, "getApkContentsSigners",
                "()[Landroid/content/pm/Signature;");
        if (clear_exception(env) || !current) { fail(15); return false; }
        jboolean has_multiple = env->CallBooleanMethod(signing, multiple);
        if (clear_exception(env) || has_multiple) { fail(16); return false; }
        signatures = static_cast<jobjectArray>(env->CallObjectMethod(signing, current));
        if (clear_exception(env)) { fail(17); return false; }
    } else {
        jfieldID field = env->GetFieldID(info_cls, "signatures",
                "[Landroid/content/pm/Signature;");
        if (clear_exception(env) || !field) { fail(11); return false; }
        signatures = static_cast<jobjectArray>(env->GetObjectField(info, field));
        if (clear_exception(env)) { fail(31); return false; }
    }
    if (clear_exception(env) || !signatures) { fail(18); return false; }
    if (clear_exception(env) || env->GetArrayLength(signatures) != 1) { fail(19); return false; }
    jobject signature = env->GetObjectArrayElement(signatures, 0);
    if (clear_exception(env) || !signature) { fail(20); return false; }
    jclass sig_cls = env->FindClass("android/content/pm/Signature");
    if (clear_exception(env) || !sig_cls) { fail(21); return false; }
    jmethodID to_bytes = env->GetMethodID(sig_cls, "toByteArray", "()[B");
    if (clear_exception(env) || !to_bytes) { fail(22); return false; }
    auto bytes = static_cast<jbyteArray>(env->CallObjectMethod(signature, to_bytes));
    if (clear_exception(env) || !bytes) { fail(23); return false; }
    jclass md_cls = env->FindClass("java/security/MessageDigest");
    if (clear_exception(env) || !md_cls) { fail(24); return false; }
    jmethodID get_instance = env->GetStaticMethodID(md_cls, "getInstance",
            "(Ljava/lang/String;)Ljava/security/MessageDigest;");
    if (clear_exception(env) || !get_instance) { fail(25); return false; }
    jstring algorithm = env->NewStringUTF("SHA-256");
    if (clear_exception(env) || !algorithm) { fail(26); return false; }
    jobject md = env->CallStaticObjectMethod(md_cls, get_instance, algorithm);
    if (clear_exception(env) || !md) { fail(27); return false; }
    jmethodID digest = env->GetMethodID(md_cls, "digest", "([B)[B");
    if (clear_exception(env) || !digest) { fail(28); return false; }
    auto hash = static_cast<jbyteArray>(env->CallObjectMethod(md, digest, bytes));
    if (clear_exception(env) || !hash) { fail(29); return false; }
    if (clear_exception(env) || env->GetArrayLength(hash) != 32) { fail(30); return false; }
    jbyte raw[32];
    env->GetByteArrayRegion(hash, 0, 32, raw);
    if (clear_exception(env)) { fail(31); return false; }
    constexpr char hex[] = "0123456789ABCDEF";
    constexpr char expected[] = "C3CEC28612A951F18A0016CD193B5CAD5404905712EE0A4BFC593FDFE0E83281";
    char actual[65];
    for (int i = 0; i < 32; ++i) {
        unsigned char v = static_cast<unsigned char>(raw[i]);
        actual[i * 2] = hex[v >> 4];
        actual[i * 2 + 1] = hex[v & 15];
    }
    actual[64] = 0;
    bool matches = std::memcmp(actual, expected, 64) == 0;
    if (!matches) fail(32);
    return matches;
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

extern "C" JNIEXPORT jint JNICALL
Java_com_goblinmini_kinozalclient_NativePlusGuard_lastFailureCode(JNIEnv*, jclass) {
    return static_cast<jint>(native_failure);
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
