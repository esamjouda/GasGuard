// Stand-in for files in the flash memory: a file is a text in the kitchen.
#pragma once
#include <Arduino.h>

class File : public Stream {
    std::string* text = nullptr;
    size_t position = 0;

public:
    File() = default;
    explicit File(std::string* text) : text(text) {}
    explicit operator bool() const { return text != nullptr; }

    size_t size() const { return text->size(); }
    int available() const { return int(text->size() - position); }
    int read() { return available() ? (unsigned char)(*text)[position++] : -1; }
    String readStringUntil(char end) {
        String line;
        for (int c; (c = read()) != -1 && c != end;) line += char(c);
        return line;
    }

    size_t write(uint8_t byte) override { *text += char(byte); return 1; }
    void println(const String& line) { *text += line + "\r\n"; }
    template <class... Values> void printf(const char* format, Values... values) {
        char line[200];
        std::snprintf(line, sizeof line, format, values...);
        *text += line;
    }
    void close() { text = nullptr; }
};
