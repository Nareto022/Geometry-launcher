#define DISCORDPP_IMPLEMENTATION
#include <discord_partner_sdk/discordpp.h>

#include <android/log.h>
#include <jni.h>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>

#define LOG_TAG "GDDiscordBridge"
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

JavaVM* gJavaVm = nullptr;
jclass gDiscordManagerClass = nullptr;
jmethodID gOnNativeStatusChangedMethod = nullptr;
jmethodID gOnNativePresenceResultMethod = nullptr;

std::mutex gMutex;
std::shared_ptr<discordpp::Client> gClient;
bool gIsReady = false;

bool gHasPendingPresence = false;
std::string gPendingDetails;
std::string gPendingState;
int64_t gPendingStartSeconds = 0;

std::string jstringToStdString(JNIEnv* env, jstring jStr) {
    if (!jStr) return "";
    const char* chars = env->GetStringUTFChars(jStr, nullptr);
    if (!chars) return "";
    std::string result(chars);
    env->ReleaseStringUTFChars(jStr, chars);
    return result;
}

void notifyKotlinStatus(bool ready, const std::string& message) {
    if (!gJavaVm || !gDiscordManagerClass || !gOnNativeStatusChangedMethod) return;

    JNIEnv* env = nullptr;
    bool attached = false;
    jint getEnvRes = gJavaVm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (getEnvRes == JNI_EDETACHED) {
        if (gJavaVm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
        attached = true;
    } else if (getEnvRes != JNI_OK) {
        return;
    }

    jstring jMsg = env->NewStringUTF(message.c_str());
    env->CallStaticVoidMethod(
        gDiscordManagerClass,
        gOnNativeStatusChangedMethod,
        static_cast<jboolean>(ready ? JNI_TRUE : JNI_FALSE),
        jMsg
    );
    if (jMsg) env->DeleteLocalRef(jMsg);

    if (attached) {
        gJavaVm->DetachCurrentThread();
    }
}

void notifyKotlinPresenceResult(bool success, const std::string& message) {
    if (!gJavaVm || !gDiscordManagerClass || !gOnNativePresenceResultMethod) return;

    JNIEnv* env = nullptr;
    bool attached = false;
    jint getEnvRes = gJavaVm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6);
    if (getEnvRes == JNI_EDETACHED) {
        if (gJavaVm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
        attached = true;
    } else if (getEnvRes != JNI_OK) {
        return;
    }

    jstring jMsg = env->NewStringUTF(message.c_str());
    env->CallStaticVoidMethod(
        gDiscordManagerClass,
        gOnNativePresenceResultMethod,
        static_cast<jboolean>(success ? JNI_TRUE : JNI_FALSE),
        jMsg
    );
    if (jMsg) env->DeleteLocalRef(jMsg);

    if (attached) {
        gJavaVm->DetachCurrentThread();
    }
}

void sendRichPresenceLocked() {
    if (!gClient) return;

    discordpp::Activity activity;
    activity.SetType(discordpp::ActivityTypes::Playing);
    activity.SetName("Geometry Dash");
    activity.SetDetails(gPendingDetails);
    if (!gPendingState.empty()) {
        activity.SetState(gPendingState);
    }

    if (gPendingStartSeconds > 0) {
        discordpp::ActivityTimestamps timestamps;
        timestamps.SetStart(static_cast<uint64_t>(gPendingStartSeconds));
        activity.SetTimestamps(timestamps);
    }

    gClient->UpdateRichPresence(activity, [](discordpp::ClientResult result) {
        if (result.Successful()) {
            LOGD("Rich Presence actualizada correctamente en Discord");
            notifyKotlinPresenceResult(true, "Rich Presence publicada en Discord");
        } else {
            LOGE("Error al publicar Rich Presence (code=%d)", static_cast<int>(result.Error()));
            notifyKotlinPresenceResult(
                false,
                "Error al publicar presencia (código " + std::to_string(static_cast<int>(result.Error())) + ")"
            );
        }
    });
}

} // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* /*reserved*/) {
    gJavaVm = vm;
    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        return JNI_ERR;
    }

    jclass localClass = env->FindClass("com/gdlauncher/app/DiscordManager");
    if (!localClass) {
        LOGE("No se encontró com/gdlauncher/app/DiscordManager");
        return JNI_ERR;
    }

    gDiscordManagerClass = reinterpret_cast<jclass>(env->NewGlobalRef(localClass));
    env->DeleteLocalRef(localClass);

    gOnNativeStatusChangedMethod = env->GetStaticMethodID(
        gDiscordManagerClass,
        "onNativeStatusChanged",
        "(ZLjava/lang/String;)V"
    );
    gOnNativePresenceResultMethod = env->GetStaticMethodID(
        gDiscordManagerClass,
        "onNativePresenceResult",
        "(ZLjava/lang/String;)V"
    );

    return JNI_VERSION_1_6;
}

extern "C" JNIEXPORT void JNICALL
Java_com_gdlauncher_app_DiscordManager_nativeInit(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jlong appId
) {
    std::lock_guard<std::mutex> lock(gMutex);
    if (gClient) return;

    gClient = std::make_shared<discordpp::Client>();
    gClient->SetApplicationId(static_cast<uint64_t>(appId));
    gIsReady = false;

    gClient->SetStatusChangedCallback([](
        discordpp::Client::Status status,
        discordpp::Client::Error error,
        int32_t errorDetail
    ) {
        if (status == discordpp::Client::Status::Ready) {
            LOGD("Discord Client Status::Ready");
            gIsReady = true;
            notifyKotlinStatus(true, "Conectado a Discord (SDK listo)");
            if (gHasPendingPresence) {
                sendRichPresenceLocked();
            }
        } else if (status == discordpp::Client::Status::Connecting) {
            LOGD("Discord Client Status::Connecting");
            notifyKotlinStatus(false, "Conectando con Discord...");
        } else if (status == discordpp::Client::Status::Disconnected) {
            gIsReady = false;
            if (error != discordpp::Client::Error::None) {
                LOGE("Discord desconectado: error=%d detail=%d", static_cast<int>(error), errorDetail);
                notifyKotlinStatus(
                    false,
                    "Error Discord SDK (" + std::to_string(static_cast<int>(error)) + ")"
                );
            } else {
                notifyKotlinStatus(false, "Desconectado de Discord");
            }
        }
    });

    LOGD("nativeInit completado para appId=%lld", static_cast<long long>(appId));
}

extern "C" JNIEXPORT void JNICALL
Java_com_gdlauncher_app_DiscordManager_nativeUpdateTokenAndConnect(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring accessToken
) {
    std::string tokenStr = jstringToStdString(env, accessToken);
    if (tokenStr.empty()) return;

    std::lock_guard<std::mutex> lock(gMutex);
    if (!gClient) {
        LOGE("nativeUpdateTokenAndConnect llamado sin cliente inicializado");
        return;
    }

    gClient->UpdateToken(
        discordpp::AuthorizationTokenType::Bearer,
        tokenStr,
        [](discordpp::ClientResult result) {
            if (result.Successful()) {
                LOGD("UpdateToken exitoso, llamando a Connect()");
                if (gClient) {
                    gClient->Connect();
                }
            } else {
                LOGE("UpdateToken falló: code=%d", static_cast<int>(result.Error()));
                notifyKotlinStatus(
                    false,
                    "Error validando token en SDK (" + std::to_string(static_cast<int>(result.Error())) + ")"
                );
            }
        }
    );
}

extern "C" JNIEXPORT void JNICALL
Java_com_gdlauncher_app_DiscordManager_nativeUpdateRichPresence(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring details,
    jstring state,
    jlong startTimestampSeconds
) {
    std::string detailsStr = jstringToStdString(env, details);
    std::string stateStr = jstringToStdString(env, state);

    std::lock_guard<std::mutex> lock(gMutex);
    if (!gClient) {
        LOGE("nativeUpdateRichPresence llamado sin cliente inicializado");
        return;
    }

    gHasPendingPresence = true;
    gPendingDetails = detailsStr;
    gPendingState = stateStr;
    gPendingStartSeconds = static_cast<int64_t>(startTimestampSeconds);

    sendRichPresenceLocked();
}

extern "C" JNIEXPORT void JNICALL
Java_com_gdlauncher_app_DiscordManager_nativeClearRichPresence(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    std::lock_guard<std::mutex> lock(gMutex);
    gHasPendingPresence = false;
    gPendingDetails.clear();
    gPendingState.clear();
    gPendingStartSeconds = 0;

    if (gClient) {
        gClient->ClearRichPresence();
        LOGD("ClearRichPresence ejecutado");
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_gdlauncher_app_DiscordManager_nativeRunCallbacks(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    std::lock_guard<std::mutex> lock(gMutex);
    discordpp::RunCallbacks();
}
