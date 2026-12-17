package top.niunaijun.blackbox;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Bundle;
import java.util.UUID;

/** Signature-protected control channel. Coordinates never enter an Activity intent. */
final class CompatControl {
    private static final String HOST = "com.clonebox.app";

    static Bundle request(Context host, Bundle args) {
        try {
            String method = args.getString("method");
            String card = args.getString("card");
            if (args.getInt("version") != 1 || card == null ||
                    !UUID.fromString(card).toString().equals(card)) return error("分身记录无法识别，请检查组件版本。");
            String pkg = args.getString("package", "");
            if (pkg.isEmpty() || HOST.equals(pkg) || LabApplication.ID.equals(pkg)
                    || "com.clonebox.bbrlab".equals(pkg)) return error("不支持嵌套启动分身引擎。");
            return dispatch(host, card, pkg, method, args);
        } catch (PackageManager.NameNotFoundException e) {
            return error("未找到原应用，请确认它已安装。");
        } catch (Exception e) {
            android.util.Log.w("CloneBoxControl", "request failed: " + e.getClass().getSimpleName());
            return error("兼容引擎无法完成操作，请重试。");
        }
    }

    private static synchronized Bundle dispatch(Context context, String card, String pkg,
                                                String method, Bundle args) throws Exception {
        SharedPreferences ids = context.getSharedPreferences("instances", Context.MODE_PRIVATE);
        String key = "user." + card;
        int user = ids.getInt(key, -1);
        boolean prepare = "prepare".equals(method);
        boolean settings = "settings".equals(method);
        boolean update = "location".equals(method);
        if (!prepare && !settings && !update && !"stop".equals(method) && !"delete".equals(method)) return error("不支持此操作。");
        if (user >= 0 && !pkg.equals(ids.getString("pkg." + card, null))) return error("分身记录不匹配。");
        if (user < 0 && !prepare && !settings) return success();
        var pm = BlackBoxCore.getBPackageManager().getServiceWithFallback();
        if (pm == null) return error("兼容引擎尚未连接，请重试。");
        if (!prepare && !settings && !update) {
            if (pm.isInstalled(pkg, user)) {
                pm.stopPackage(pkg, user);
                if ("delete".equals(method)) {
                    pm.uninstallPackageAsUser(pkg, user);
                    if (pm.isInstalled(pkg, user)) return error("未能删除该分身。");
                }
            }
            if ("delete".equals(method)) {
                GuestNotifications.cancel(context, pkg, user);
                GuestAccess.remove(pkg, user);
                GuestLocation.remove(pkg, user);
                if (!ids.edit().remove(key).remove("pkg." + card).remove("card." + user)
                        .remove("name." + card).commit()) return error("无法移除记录。");
            }
            return success();
        }

        double lat = args.getDouble("lat", Double.NaN);
        double lon = args.getDouble("lon", Double.NaN);
        // Keep accepting older hosts that opened settings without sending any route.
        boolean route = !settings || args.containsKey("systemLocation") || args.containsKey("lat") || args.containsKey("lon");
        boolean system = args.getBoolean("systemLocation", false);
        if (route && (system ? args.containsKey("lat") || args.containsKey("lon")
                : !(Math.abs(lat) <= 90 && Math.abs(lon) <= 180))) return error("分身位置配置不完整。");
        if (update) {
            if (pm.isInstalled(pkg, user)) pm.stopPackage(pkg, user);
            return GuestLocation.configure(context, pkg, user, system, lat, lon)
                    ? success() : error("分身位置读回校验失败。");
        }
        ApplicationInfo source = context.getPackageManager().getApplicationInfo(pkg, 0);
        if (!source.enabled || !pkg.equals(source.packageName)) return error("原应用不可用。");
        if (prepare && source.splitSourceDirs != null && source.splitSourceDirs.length > 0) {
            return error("此版本暂不支持拆分安装包。");
        }
        if (user < 0) {
            user = ids.getInt("next", 0);
            if (user < 0 || user > 20000) return error("分身编号已用尽。");
            if (!ids.edit().putInt("next", user + 1).putInt(key, user)
                    .putString("pkg." + card, pkg).commit()) return error("无法保存分身编号。");
        }
        String name = args.getString("name", pkg);
        if (!ids.edit().putString("card." + user, card).putString("name." + card, name).commit())
            return error("无法保存分身设置。");
        if (settings) {
            if (route && !GuestLocation.configured(pkg, user)
                    && !GuestLocation.configure(context, pkg, user, system, lat, lon))
                return error("未能初始化分身位置。");
            Bundle reply = success();
            reply.putInt("settingsUser", user);
            return reply;
        }
        if (!pm.isInstalled(pkg, user)) {
            var result = BlackBoxCore.get().installPackageAsUser(pkg, user);
            if (result == null || !result.success || !pm.isInstalled(pkg, user)) {
                return error("兼容引擎导入原应用失败。");
            }
        }
        if (!GuestLocation.configure(context, pkg, user, system, lat, lon)) return error("分身位置读回校验失败。");
        Bundle reply = success();
        reply.putInt("user", user);
        return reply;
    }

    private static Bundle success() {
        Bundle result = new Bundle();
        result.putBoolean("ok", true);
        return result;
    }

    static Bundle error(String message) {
        android.util.Log.w("CloneBoxControl", message);
        Bundle result = new Bundle();
        result.putString("error", message);
        return result;
    }

}
