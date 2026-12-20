package hev.htproxy;

/**
 * JNI contract used by the official HEV Android build (2.21.0).
 * Keep this package and class name unchanged unless HEV is rebuilt with
 * different PKGNAME / CLSNAME compiler definitions.
 */
public final class TProxyService {
    private static final boolean LIBRARY_LOADED;
    private static final String LOAD_ERROR;

    private TProxyService() {}

    public static native boolean TProxyStartService(String configPath, int tunFd);
    public static native boolean TProxyStopService();
    public static native boolean TProxyIsRunning();
    public static native long[] TProxyGetStats();

    public static boolean isLibraryLoaded() {
        return LIBRARY_LOADED;
    }

    public static String getLoadError() {
        return LOAD_ERROR;
    }

    static {
        boolean loaded = false;
        String error = null;
        try {
            System.loadLibrary("hev-socks5-tunnel");
            loaded = true;
        } catch (UnsatisfiedLinkError e) {
            error = e.getMessage();
        }
        LIBRARY_LOADED = loaded;
        LOAD_ERROR = error;
    }
}
