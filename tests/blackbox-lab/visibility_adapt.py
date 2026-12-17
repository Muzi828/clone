"""Route broad guest package queries through the per-card visibility policy."""


def adapt(name, text):
    if name != "IPackageManagerProxy":
        return text
    start = text.index('    @ProxyMethod("getInstalledApplications")')
    end = text.index('    @ProxyMethod("getApplicationInfo")', start)
    if '    @ProxyMethod("getInstalledPackages")' not in text[start:end] or (
            '@ProxyMethod("queryIntentActivities")' in text):
        raise ValueError("Unexpected BlackBox package enumeration hooks")
    # MethodHook.isEnable() limits these hooks to guest processes.
    return text[:start] + """    @top.niunaijun.blackbox.fake.hook.ProxyMethods({
            "getInstalledApplications", "getInstalledPackages", "queryIntentActivities"})
    public static final class GuestAppLists extends MethodHook {
        @Override
        protected Object hook(Object who, Method method, Object[] args) throws Throwable {
            return top.niunaijun.blackbox.GuestVisibility.query(who, method, args);
        }
    }

""" + text[end:]
