// Stand-in for the Firebase library: the Realtime Database is a table in the kitchen (kitchen.cloud).
#pragma once
#include <Arduino.h>

struct FirebaseAuth { struct { String email, password; } user; };

struct FirebaseConfig {
    String api_key, database_url;
    void (*token_status_callback)(int) = nullptr;
    struct { int wifiReconnect, socketConnection, serverResponse, rtdbKeepAlive; } timeout;
};

struct FirebaseData {
    bool connection_open = false;       // the first request opens the encrypted connection, clear() closes it
    void setBSSLBufferSize(int, int) {}
    void setResponseSize(int) {}
    void clear() { connection_open = false; }
    String errorReason() { return "no connection"; }
};

struct FirebaseJsonData {
    bool success = false;
    double number = 0;
    template <class T> T to() { return T(number); }
};

// A flat JSON object such as {"status":"LEAK","gas_ppm":812}. The firmware needs no more.
class FirebaseJson {
    std::string text;       // without the braces

    void add(const std::string& name, const std::string& value) {
        text += (text.empty() ? "\"" : ",\"") + name + "\":" + value;
    }

public:
    std::vector<std::pair<std::string, std::string>> plain;         // name and value without quotes, for updateNode()

    void set(const char* name, const char* value) { add(name, "\"" + std::string(value) + "\""); plain.push_back({name, value}); }
    void set(const char* name, bool value) { add(name, value ? "true" : "false"); plain.push_back({name, value ? "true" : "false"}); }
    void set(const char* name, int value) { add(name, std::to_string(value)); plain.push_back({name, std::to_string(value)}); }
    void set(const char* name, double value) { add(name, std::to_string(value)); plain.push_back({name, std::to_string(value)}); }

    String raw() const { return "{" + text + "}"; }
    void setJsonData(const String& json) { text = json.substr(1, json.size() - 2); }
    bool get(FirebaseJsonData& result, const char* name) const {
        size_t at = text.find("\"" + std::string(name) + "\":");
        result.success = at != std::string::npos;
        if (result.success) result.number = std::atof(text.c_str() + at + std::strlen(name) + 3);
        return result.success;
    }
};

class RealtimeDatabase {
    // "session" for /devices/.../history/sessions/1760000600000, otherwise the last part of the path
    static std::string name_of(const std::string& path) {
        return path.find("/sessions/") != std::string::npos ? "session" : path.substr(path.rfind('/') + 1);
    }

    static bool take_one(std::map<std::string, int>& failures, const std::string& name) {
        return failures[name] > 0 && failures[name]--;
    }

    // All values of one call arrive together, or none of them
    bool write(FirebaseData* connection, const std::vector<std::pair<std::string, std::string>>& values) {
        delay(150);
        if (!kitchen.wifi) return false;
        connection->connection_open = true;
        for (auto& [path, value] : values) if (take_one(kitchen.fail_writes, name_of(path))) return false;
        bool answer_arrives = true;
        for (auto& [path, value] : values) {
            kitchen.cloud[path] = value;
            kitchen.writes.push_back({kitchen.ms / 1000.0, name_of(path), value});
            if (take_one(kitchen.lose_answers, name_of(path))) answer_arrives = false;
        }
        return answer_arrives;
    }

public:
    bool setString(FirebaseData* connection, const String& path, const char* value) { return write(connection, {{path, value}}); }
    bool setInt(FirebaseData* connection, const String& path, int value) { return write(connection, {{path, std::to_string(value)}}); }
    bool setBool(FirebaseData* connection, const String& path, bool value) { return write(connection, {{path, value ? "true" : "false"}}); }
    bool setJSON(FirebaseData* connection, const char* path, FirebaseJson* json) { return write(connection, {{path, json->raw()}}); }
    bool updateNode(FirebaseData* connection, const char* path, FirebaseJson* json) {
        std::vector<std::pair<std::string, std::string>> values;
        for (auto& [name, value] : json->plain) values.push_back({std::string(path) + "/" + name, value});
        return write(connection, values);
    }
    bool getBool(FirebaseData* connection, const String& path, bool* value) {
        delay(100);
        if (!kitchen.wifi) return false;
        connection->connection_open = true;
        *value = kitchen.cloud[path] == "true";
        return true;
    }
};

class FirebaseClient {
    bool started = false;
    uint64_t start = 0;

public:
    RealtimeDatabase RTDB;
    void begin(FirebaseConfig*, FirebaseAuth*) { started = true; start = kitchen.ms; }
    void reset(FirebaseConfig*) { started = false; }
    void reconnectWiFi(bool) {}
    bool ready() { return started && kitchen.wifi && kitchen.ms - start > 4000; }      // the login takes some seconds
};
inline FirebaseClient Firebase;
