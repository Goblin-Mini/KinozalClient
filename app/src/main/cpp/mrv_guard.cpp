#include <jni.h>
#include <array>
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

jbyteArray digest(JNIEnv* env, jbyteArray challenge, jstring package_name, jstring grant_digest) {
    jsize n = env->GetArrayLength(challenge);
    jsize p = env->GetStringUTFLength(package_name);
    jsize g = env->GetStringUTFLength(grant_digest);
    const char* ps = env->GetStringUTFChars(package_name, nullptr);
    const char* gs = env->GetStringUTFChars(grant_digest, nullptr);
    std::string input(static_cast<size_t>(n + p + g) + 19, '\0');
    env->GetByteArrayRegion(challenge, 0, n, reinterpret_cast<jbyte*>(&input[0]));
    size_t off = static_cast<size_t>(n);
    std::memcpy(&input[off], ps, p); off += p;
    std::memcpy(&input[off], gs, g); off += g;
    constexpr char suffix[] = "mrv-plus-runtime-v1";
    std::memcpy(&input[off], suffix, sizeof(suffix) - 1);
    env->ReleaseStringUTFChars(package_name, ps);
    env->ReleaseStringUTFChars(grant_digest, gs);

    jclass md_cls = env->FindClass("java/security/MessageDigest");
    jmethodID get_instance = env->GetStaticMethodID(md_cls, "getInstance",
            "(Ljava/lang/String;)Ljava/security/MessageDigest;");
    jobject md = env->CallStaticObjectMethod(md_cls, get_instance, env->NewStringUTF("SHA-256"));
    jmethodID digest_method = env->GetMethodID(md_cls, "digest", "([B)[B");
    jbyteArray data = env->NewByteArray(static_cast<jsize>(off + sizeof(suffix) - 1));
    env->SetByteArrayRegion(data, 0, static_cast<jsize>(off + sizeof(suffix) - 1),
            reinterpret_cast<const jbyte*>(input.data()));
    return static_cast<jbyteArray>(env->CallObjectMethod(md, digest_method, data));
}
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_goblinmini_kinozalclient_NativePlusGuard_createChallenge(JNIEnv* env, jclass) {
    std::array<uint8_t, 32> bytes{};
    if (!read_random(bytes.data(), bytes.size())) return nullptr;
    jbyteArray result = env->NewByteArray(static_cast<jsize>(bytes.size()));
    env->SetByteArrayRegion(result, 0, static_cast<jsize>(bytes.size()),
            reinterpret_cast<const jbyte*>(bytes.data()));
    return result;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_goblinmini_kinozalclient_NativePlusGuard_verifyChallenge(
        JNIEnv* env, jclass, jobject context, jbyteArray challenge,
        jbyteArray response, jstring grant_digest) {
    if (!context || !challenge || !response || !grant_digest
            || env->GetArrayLength(challenge) != 32 || env->GetArrayLength(response) != 32) {
        return JNI_FALSE;
    }
    if (!has_expected_signer(env, context)) return JNI_FALSE;
    jmethodID get_name = env->GetMethodID(env->GetObjectClass(context), "getPackageName",
            "()Ljava/lang/String;");
    auto package_name = static_cast<jstring>(env->CallObjectMethod(context, get_name));
    if (!package_name || env->ExceptionCheck()) return JNI_FALSE;
    jbyteArray expected = digest(env, challenge, package_name, grant_digest);
    if (!expected || env->ExceptionCheck()) return JNI_FALSE;
    jbyte a[32], b[32];
    env->GetByteArrayRegion(expected, 0, 32, a);
    env->GetByteArrayRegion(response, 0, 32, b);
    unsigned int difference = 0;
    for (int i = 0; i < 32; ++i) difference |=
            static_cast<unsigned char>(a[i]) ^ static_cast<unsigned char>(b[i]);
    return difference == 0 ? JNI_TRUE : JNI_FALSE;
}
