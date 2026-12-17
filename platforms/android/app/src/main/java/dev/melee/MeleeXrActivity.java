package dev.melee;

/* The immersive half of the XREAL Aura build (MELEE_XR=aura). It is only
 * declared in the XR manifest overlay (platforms/android/app/src/aura), where
 * it runs in its own ":xr" process: SDL keeps process-wide state, so the
 * launcher panel and the game each get a fresh process. MeleeActivity
 * launches it with the chosen disc as the "disc" extra, which skips the
 * launcher (MeleeActivity.getArguments). */
public class MeleeXrActivity extends MeleeActivity {
    @Override
    protected void onCreate(android.os.Bundle savedInstanceState) {
        /* Before SDL loads the native library and starts main. AURORA_XR turns
         * on OpenXR presentation (extern/aurora/lib/xr); MELEE_XR_ACTIVITY
         * tells main.c which half of the hybrid app this process is. */
        try {
            android.system.Os.setenv("AURORA_XR", "1", true);
            android.system.Os.setenv("MELEE_XR_ACTIVITY", "1", true);
        } catch (android.system.ErrnoException e) {
            android.util.Log.e("melee", "setenv failed", e);
        }
        super.onCreate(savedInstanceState);
        /* Only the panel asks for it; a game started another way (adb,
         * Restart) never does. The log tells whether hands can work. */
        android.util.Log.i("melee", "xr: HAND_TRACKING permission "
            + (checkSelfPermission("android.permission.HAND_TRACKING")
               == android.content.pm.PackageManager.PERMISSION_GRANTED ? "granted" : "not granted"));
    }
}
