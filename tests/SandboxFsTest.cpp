// Run with a host C++11 compiler, e.g. c++ tests/SandboxFsTest.cpp -o /tmp/sandbox-test
#include <cassert>
#include <cstdio>
#include <cstdlib>
#include <cstring>

#ifdef _WIN32
// The Windows CRT lacks these two POSIX functions. A nonzero guard byte
// makes reading past the terminator visible even without AddressSanitizer.
static int setenv(const char *key, const char *value, int) {
    return _putenv_s(key, value);
}
static char *strndup(const char *s, size_t max) {
    const size_t n = strnlen(s, max);
    char *copy = static_cast<char *>(malloc(n + 3));
    memcpy(copy, s, n);
    memcpy(copy + n, "\0!", 3);
    return copy;
}
#endif

#include "../vendor/VirtualApp/lib/src/main/jni/Foundation/Path.cpp"
#include "../vendor/VirtualApp/lib/src/main/jni/Foundation/SandboxFs.cpp"

static void check(const char *input, const char *expected, bool reverse = false) {
    int result = NOT_MATCH;
    const char *out = reverse ? reverse_relocate_path(input) : relocate_path(input, &result);
    assert(out && strcmp(out, expected) == 0);
    assert(reverse || result == MATCH);
    if (out != input) free(const_cast<char *>(out));
}

int main() {
    add_replace_item("/sdcard/", "/private/photos/");
    add_replace_item("/a/longer/source/", "/short/");
    add_keep_item("/sdcard/kept/");
    add_forbidden_item("/sdcard/blocked/");

    check("/sdcard", "/private/photos/");
    check("/sdcard/", "/private/photos/");
    check("/sdcard/file", "/private/photos/file");
    check("/private/photos", "/sdcard/", true);
    check("/private/photos/file", "/sdcard/file", true);

    int result;
    const char *sibling = "/sdcard2";
    const char *kept = "/sdcard/kept";
    assert(relocate_path(sibling, &result) == sibling && result == NOT_MATCH);
    assert(relocate_path(kept, &result) == kept && result == KEEP);
    assert(!relocate_path("/sdcard/blocked", &result) && result == FORBID && errno == EACCES);

    char forward[sizeof("/private/photos/")] = "/sdcard";
    assert(relocate_path_inplace(forward, sizeof(forward) - 1, &result) == -1);
    assert(strcmp(forward, "/sdcard") == 0);
    assert(relocate_path_inplace(forward, sizeof(forward), &result) == 0);
    assert(strcmp(forward, "/private/photos/") == 0);
    char reverse[sizeof("/a/longer/source/")] = "/short";
    assert(reverse_relocate_path_inplace(reverse, sizeof(reverse) - 1) == -1);
    assert(strcmp(reverse, "/short") == 0);
    assert(reverse_relocate_path_inplace(reverse, sizeof(reverse)) == 0);
    assert(strcmp(reverse, "/a/longer/source/") == 0);
    puts("SandboxFsTest passed");
}
