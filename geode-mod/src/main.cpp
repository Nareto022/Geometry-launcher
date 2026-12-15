#include <Geode/Geode.hpp>
#include <Geode/modify/PlayLayer.hpp>
#include <Geode/modify/LevelEditorLayer.hpp>
#include <Geode/modify/LevelSearchLayer.hpp>
#include <Geode/modify/LevelBrowserLayer.hpp>
#include <Geode/modify/MenuLayer.hpp>

#include <arpa/inet.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>

#include <chrono>
#include <condition_variable>
#include <mutex>
#include <string>
#include <thread>

using namespace geode::prelude;

namespace {

constexpr int PRESENCE_PORT = 24742;

std::mutex gQueueMutex;
std::condition_variable gQueueCv;
std::string gPendingJson;
bool gHasPending = false;
bool gWorkerStarted = false;

std::string escapeJson(std::string const& input) {
    std::string out;
    out.reserve(input.size() + 8);
    for (char c : input) {
        switch (c) {
            case '\"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default: out += c; break;
        }
    }
    return out;
}

void postJsonToLocalApp(std::string const& jsonBody) {
    int sock = socket(AF_INET, SOCK_STREAM, 0);
    if (sock < 0) return;

    struct timeval timeout{};
    timeout.tv_sec = 1;
    timeout.tv_usec = 0;
    setsockopt(sock, SOL_SOCKET, SO_SNDTIMEO, &timeout, sizeof(timeout));
    setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, &timeout, sizeof(timeout));

    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_port = htons(PRESENCE_PORT);
    inet_pton(AF_INET, "127.0.0.1", &addr.sin_addr);

    if (connect(sock, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) == 0) {
        std::string request =
            "POST /presence HTTP/1.1\r\n"
            "Host: 127.0.0.1:24742\r\n"
            "Content-Type: application/json\r\n"
            "Content-Length: " + std::to_string(jsonBody.size()) + "\r\n"
            "Connection: close\r\n\r\n" +
            jsonBody;

        size_t totalSent = 0;
        while (totalSent < request.size()) {
            ssize_t sent = send(sock, request.data() + totalSent, request.size() - totalSent, 0);
            if (sent <= 0) break;
            totalSent += static_cast<size_t>(sent);
        }
    }

    close(sock);
}

void ensureWorkerStarted() {
    if (gWorkerStarted) return;
    gWorkerStarted = true;

    std::thread([]() {
        while (true) {
            std::string payload;
            {
                std::unique_lock<std::mutex> lock(gQueueMutex);
                gQueueCv.wait(lock, []() { return gHasPending; });
                payload = std::move(gPendingJson);
                gHasPending = false;
            }
            postJsonToLocalApp(payload);
        }
    }).detach();
}

void sendPresenceState(
    std::string const& status,
    std::string const& levelName = "",
    int percent = -1,
    bool isPractice = false
) {
    ensureWorkerStarted();

    std::string json =
        std::string("{\"status\":\"") + escapeJson(status) +
        "\",\"level\":\"" + escapeJson(levelName) +
        "\",\"percent\":" + std::to_string(percent) +
        ",\"practice\":" + (isPractice ? "true" : "false") + "}";

    {
        std::lock_guard<std::mutex> lock(gQueueMutex);
        gPendingJson = std::move(json);
        gHasPending = true;
    }
    gQueueCv.notify_one();
}

} // namespace

class $modify(GDPresencePlayLayer, PlayLayer) {
    struct Fields {
        int lastSentPercent = -1;
        bool lastSentPractice = false;
        std::chrono::steady_clock::time_point lastSendTime = std::chrono::steady_clock::now();
    };

    void sendCurrentLevelState(bool force) {
        int pct = this->getCurrentPercentInt();
        bool prac = this->m_isPracticeMode;
        auto now = std::chrono::steady_clock::now();
        auto elapsedMs = std::chrono::duration_cast<std::chrono::milliseconds>(
            now - m_fields->lastSendTime
        ).count();

        bool modeChanged = (prac != m_fields->lastSentPractice);
        bool percentChanged = (pct != m_fields->lastSentPercent);

        if (!force && !modeChanged && (!percentChanged || (elapsedMs < 1500 && pct < 100))) {
            return;
        }

        m_fields->lastSentPercent = pct;
        m_fields->lastSentPractice = prac;
        m_fields->lastSendTime = now;

        std::string levelName = m_level ? std::string(m_level->m_levelName) : "Nivel";
        sendPresenceState("playing", levelName, pct, prac);
    }

    void setupHasCompleted() {
        PlayLayer::setupHasCompleted();
        sendCurrentLevelState(true);
    }

    void postUpdate(float dt) {
        PlayLayer::postUpdate(dt);
        sendCurrentLevelState(false);
    }

    void togglePracticeMode(bool practice) {
        PlayLayer::togglePracticeMode(practice);
        sendCurrentLevelState(true);
    }

    void onQuit() {
        PlayLayer::onQuit();
        sendPresenceState("menu");
    }
};

class $modify(GDPresenceEditorLayer, LevelEditorLayer) {
    bool init(GJGameLevel* level, bool noUI) {
        if (!LevelEditorLayer::init(level, noUI)) return false;
        std::string levelName = level ? std::string(level->m_levelName) : "";
        sendPresenceState("editor", levelName);
        return true;
    }
};

class $modify(GDPresenceSearchLayer, LevelSearchLayer) {
    bool init(int type) {
        if (!LevelSearchLayer::init(type)) return false;
        sendPresenceState("searching");
        return true;
    }
};

class $modify(GDPresenceBrowserLayer, LevelBrowserLayer) {
    bool init(GJSearchObject* object) {
        if (!LevelBrowserLayer::init(object)) return false;
        sendPresenceState("searching");
        return true;
    }
};

class $modify(GDPresenceMenuLayer, MenuLayer) {
    bool init() {
        if (!MenuLayer::init()) return false;
        sendPresenceState("menu");
        return true;
    }
};
