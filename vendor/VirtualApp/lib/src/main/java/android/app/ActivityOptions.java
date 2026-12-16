// Modified by CloneBox: Android 15 binary-name compatibility declarations (2026-12-16).
package android.app;

/**
 * Stub for android.app.ActivityOptions. At runtime the framework class is used.
 *
 * @author weishu
 * @date 2021/2/24.
 */

public class ActivityOptions {
}

/**
 * Compile-time binary-name stub for Android 15's ActivityOptions.SceneTransitionInfo.
 * javac resolves ActivityOptions against the SDK 30 boot class path in qualified
 * member lookups, where this nested type does not exist. Using its binary name
 * avoids that lookup and produces the exact same JVM/Dex parameter descriptor.
 * The parent-first runtime loader resolves the actual framework nested class.
 */
class ActivityOptions$SceneTransitionInfo {
}
