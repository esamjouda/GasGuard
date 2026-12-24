// Stand-in for the file system: a table of names and texts.
#pragma once
#include "FS.h"

class LittleFSClass {
public:
    bool begin(bool) { return true; }
    bool exists(const char* name) { return kitchen.files.count(name) > 0; }
    bool remove(const char* name) { return kitchen.files.erase(name) > 0; }
    bool format() { kitchen.files.clear(); return true; }
    bool rename(const char* from, const char* to) {
        if (!exists(from)) return false;
        std::string content = kitchen.files[from];
        kitchen.files.erase(from);
        kitchen.files[to] = content;
        return true;
    }
    File open(const char* name, const char* mode) {
        if (mode[0] == 'r' && !exists(name)) return File();
        if (mode[0] == 'w') kitchen.files[name].clear();
        return File(&kitchen.files[name]);
    }
};
inline LittleFSClass LittleFS;
