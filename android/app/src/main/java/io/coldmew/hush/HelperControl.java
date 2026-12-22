package io.coldmew.hush;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import io.coldmew.hush.adb.AdbConnection;
import io.coldmew.hush.adb.AdbKey;
import io.coldmew.hush.adb.AdbMdns;
import io.coldmew.hush.helper.Commands;
import io.coldmew.hush.helper.HushHelper;
import java.util.ArrayDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

// Keeps Hush's own helper running, so skipping works with Hush as the only app.
//  - start(): finds Wireless debugging's port on this phone (mDNS), connects with Hush's paired
//    key, starts the helper and waits for it to hand over its Binder.
//  - Self-healing: if the helper dies, it is started again (at most 3 times in 10 minutes); if that
//    is not possible, skipping falls back to Mute and one "tap to fix" notification is shown.
//  - Turning Wireless debugging on (by the user) starts the helper by itself; so does USB
//    debugging where the user set up adb over TCP (`adb tcpip 5555`), with no Wi-Fi needed.
//  - After a reboot (Android turns Wireless debugging off): one "Tap to resume" notification, or,
//    if the user opted in, an automatic restart followed by the per-phone test: Wireless debugging
//    is switched off again and kept off only if the helper survives that on this phone.
//  - On a rooted phone the user may choose root instead (Root): the helper is then started with su,
//    with no Wi-Fi or Wireless debugging involved; the same restart limits and notices apply.
// Hush only ever changes the Wireless debugging setting (never USB debugging or Developer options),
// and only with WRITE_SECURE_SETTINGS (granted once by the helper) on Android 13+.
final class HelperControl {
    enum Result { READY, UNSUPPORTED, NOT_PAIRED, NO_WIFI, DEBUGGING_OFF, FAILED }

    static final String ADB_WIFI = "adb_wifi_enabled";
    static final String PAIR_NAME = "Hush";
    static final int ADB_TCP_PORT = 5555;   // `adb tcpip 5555` by the user, the port every guide uses
    // Why Hush won't open adb over TCP on this phone (and turns "Restart without Wi-Fi" off).
    static final String NO_KEY = "this phone's adb lets anyone in without a key (unlocked bootloader or debug build)";
    private static final long WINDOW = 10 * 60_000L;
    private static final int MAX_RESTARTS = 3;

    private static final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "hush-helper"));
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final ArrayDeque<Long> restarts = new ArrayDeque<>();
    private static volatile Result last;
    private static volatile String lastError = "", lastLogged = "";
    private static volatile boolean pending, phoneTestRunning, booting, turnedOn, switching, tcpTried;
    // When the user last switched USB debugging on: only then may adb over TCP ask them to allow Hush.
    private static volatile long usbOnAt = -60_000L;
    private static final long PROMPT_WINDOW = 15_000L;
    private static boolean initialized;
    private static ConnectivityManager.NetworkCallback wifiWait;

    private HelperControl() {}

    // From App.onCreate.
    static synchronized void init(Context ctx) {
        if (initialized) return;
        initialized = true;
        Context c = ctx.getApplicationContext();
        HushHelper.addListener(connected -> {
            if (connected) onConnected(c); else onDied(c);
        });
        if (Build.VERSION.SDK_INT >= 30) {
            android.net.Uri usb = Settings.Global.getUriFor(Settings.Global.ADB_ENABLED);
            ContentObserver debugging = new ContentObserver(main) {
                @Override public void onChange(boolean self, android.net.Uri uri) {
                    if (usb.equals(uri) && usbDebuggingOn(c)) usbOnAt = SystemClock.elapsedRealtime();
                    // The user (or Hush) turned Wireless debugging on, or USB debugging (with adb
                    // over TCP set up, enough to start without Wi-Fi): start the helper. A running
                    // helper may be handing its Binder over again right now (Hush's process was
                    // restarted), and adbd needs a moment to start, so look again after a moment.
                    main.postDelayed(() -> {
                        if ((debuggingOn(c) || usbDebuggingOn(c)) && wanted(c) && !HushHelper.ready() && !phoneTestRunning)
                            ensure(c, false, false);
                    }, 2500);
                }
            };
            c.getContentResolver().registerContentObserver(Settings.Global.getUriFor(ADB_WIFI), false, debugging);
            c.getContentResolver().registerContentObserver(usb, false, debugging);
            // A helper that outlived Hush's process hands its Binder over within about a second; if
            // none came (after a reboot, or it died meanwhile), act now as after a boot. Android
            // starts Hush's process right after the unlock (to bind the ad watcher), but delivers
            // BOOT_COMPLETED to it only after many other apps: up to ~16 s later.
            // After a reboot no helper can have survived, so there is nothing to wait for.
            main.postDelayed(() -> onBoot(c), new Prefs(c).helperBoot() == bootCount(c) ? 3000 : 0);
        }
    }

    static boolean supported() { return Build.VERSION.SDK_INT >= 30; }

    // Skipping should run through Hush's helper.
    static boolean wanted(Context c) {
        Prefs p = new Prefs(c);
        return supported() && p.enabled() && Prefs.MODE_RESTART.equals(p.mode()) && (p.paired() || p.root());
    }

    static Result lastResult() { return last; }

    // ---- Wireless debugging setting ----

    static boolean debuggingOn(Context c) {
        return Settings.Global.getInt(c.getContentResolver(), ADB_WIFI, 0) == 1;
    }

    static boolean usbDebuggingOn(Context c) {
        return Settings.Global.getInt(c.getContentResolver(), Settings.Global.ADB_ENABLED, 0) == 1;
    }

    // Hush may switch Wireless debugging itself (Android 13+, after the helper granted the permission).
    static boolean canToggleDebugging(Context c) {
        return Build.VERSION.SDK_INT >= 33
                && c.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }

    static boolean setDebugging(Context c, boolean on) {
        if (!canToggleDebugging(c)) return false;
        if (BuildConfig.DEBUG) Log.d(Hush.TAG, "wireless debugging -> " + on, new Throwable());
        try {
            return Settings.Global.putInt(c.getContentResolver(), ADB_WIFI, on ? 1 : 0);
        } catch (SecurityException e) {
            return false;
        }
    }

    // Turns Wireless debugging off and keeps it off for a few seconds: right after a reboot Android
    // can switch it on again by itself (seen on a recent Android version about 20 s after boot), shortly after
    // Hush switched it off. At most three corrections, so Hush never fights the system for long.
    // Never while USB debugging is off: with both off Android stops its debugging service and the
    // helper with it. So USB debugging is turned on first (Skip only); if it stays off, Wireless
    // debugging stays on.
    static void keepDebuggingOff(Context c) {
        if (!keepRunningOffWifi(c)) { Log.i(Hush.TAG, "USB debugging is off: leaving Wireless debugging on"); return; }
        setDebugging(c, false);
        for (int i = 0; i < 3; i++) {
            SystemClock.sleep(2000);
            if (!debuggingOn(c)) continue;
            Log.i(Hush.TAG, "Wireless debugging was switched on again; switching it off");
            setDebugging(c, false);
        }
    }

    static boolean onWifi(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        if (cm == null) return false;
        for (Network n : cm.getAllNetworks()) {   // Wi-Fi may be up while mobile data is the default
            NetworkCapabilities x = cm.getNetworkCapabilities(n);
            if (x != null && x.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return true;
        }
        return false;
    }

    // ---- starting ----

    // Blocking (never on the main thread). mayEnable: Hush may turn Wireless debugging on first.
    static synchronized Result start(Context ctx, boolean mayEnable) {
        Context c = ctx.getApplicationContext();
        Result r = startLocked(c, mayEnable);
        last = r;
        Log.i(Hush.TAG, "helper start: " + r + (r == Result.READY ? "" : " " + lastError));
        // A failed start is shown in the activity log (once per reason), for the user and bug reports.
        String failure = r == Result.READY || r == Result.UNSUPPORTED ? "" : lastError;
        if (!failure.isEmpty() && !failure.equals(lastLogged)) Events.add(c, Events.INFO, "Skipping helper didn't start: " + failure
                + (r == Result.NO_WIFI ? " (it starts only on Wi-Fi; ads are muted until Wi-Fi is back)" : ""));
        lastLogged = failure;
        return r;
    }

    private static Result startLocked(Context c, boolean mayEnable) {
        if (HushHelper.ready()) return Result.READY;
        if (!supported()) return Result.UNSUPPORTED;
        if (new Prefs(c).root()) {   // needs neither Wi-Fi nor Wireless debugging
            String why = Root.startHelper(c);
            lastError = why == null ? "" : why;
            return why == null ? Result.READY : Result.FAILED;
        }
        // adb over TCP (opened by Hush, see openTcp, or by the user with `adb tcpip 5555`; Android
        // keeps it until the next reboot): adbd then listens on that port whenever it runs, also for
        // USB debugging alone, so the helper starts without Wi-Fi, e.g. right after USB debugging is
        // switched on again. Best effort: anything that fails goes the usual way below. Right after
        // the user switched USB debugging on, a key adb no longer allows (the 7-day timeout) may ask
        // them to allow it again; never at any other moment.
        int tcp = tcpPort(c);
        if (tcp > 0) {
            try {
                startOver(c, tcp, SystemClock.elapsedRealtime() - usbOnAt < PROMPT_WINDOW);
                if (HushHelper.ready()) {
                    lastError = "";
                    Events.add(c, Events.INFO, "Skipping helper started through adb over TCP (port " + tcp + ")");
                    return Result.READY;
                }
            } catch (Exception e) {
                Log.i(Hush.TAG, "adb over TCP: " + e);
            }
        }
        if (!onWifi(c)) { lastError = "no Wi-Fi"; return Result.NO_WIFI; }
        boolean wasOn = debuggingOn(c);
        if (!wasOn && !(mayEnable && setDebugging(c, true))) { lastError = "Wireless debugging is off"; return Result.DEBUGGING_OFF; }
        turnedOn = !wasOn;
        int port = AdbMdns.find(c, AdbMdns.TLS_CONNECT, wasOn ? 4000 : 10000);
        // Just switched on, Wireless debugging can take longer than 10 s to announce its port (seen
        // on Xiaomi): one more look before calling the start failed.
        if (port <= 0 && !wasOn && debuggingOn(c)) port = AdbMdns.find(c, AdbMdns.TLS_CONNECT, 10000);
        if (port <= 0) {
            lastError = "Wireless debugging port not found";
            return debuggingOn(c) ? Result.FAILED : Result.DEBUGGING_OFF;
        }
        for (int attempt = 1; ; attempt++) {
            try {
                startOver(c, port, false);
                break;
            } catch (AdbConnection.NotPairedException e) {
                // Right after Wireless debugging is switched on, adbd can drop the first connections
                // while it starts up, and the port found first can be the one from before. Marking
                // the pairing as lost sends the user through pairing again (issue #12), so it takes
                // three refusals over about 5 s, with the port looked up again each time.
                if (attempt < 3) {
                    SystemClock.sleep(1500L * attempt);
                    int again = AdbMdns.find(c, AdbMdns.TLS_CONNECT, 3000);
                    if (again > 0) port = again;
                    continue;
                }
                new Prefs(c).paired(false);
                lastError = "not paired";
                return Result.NOT_PAIRED;
            } catch (Exception e) {
                lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
                return Result.FAILED;
            }
        }
        if (!HushHelper.ready()) { lastError = "helper did not connect"; return Result.FAILED; }
        new Prefs(c).paired(true);
        // The user's own setting at this start (not one Hush switched on just for it).
        if (!turnedOn) new Prefs(c).debuggingWasOn(true);
        else if (!new Prefs(c).autoRestart()) new Prefs(c).debuggingWasOn(true);
        lastError = "";
        return Result.READY;
    }

    // Runs the start command over adb on this phone's port. The connection stays open until the
    // helper has handed over its Binder: closing it right after the start command can end the
    // helper before it has detached from the session.
    private static void startOver(Context c, int port, boolean mayPrompt) throws Exception {
        try (AdbConnection adb = AdbConnection.open(AdbKey.get(c), "127.0.0.1", port, mayPrompt)) {
            adb.shell(HushHelper.startCommand(c));
            long end = SystemClock.elapsedRealtime() + 8000;
            while (!HushHelper.ready() && SystemClock.elapsedRealtime() < end) SystemClock.sleep(50);
        }
    }

    // "Use root" on the setup screen: start the helper with root, replacing one started over Wireless
    // debugging. Hush keeps using root only if that worked; otherwise skipping goes on as before.
    static void useRootAsync(Context ctx, java.util.function.Consumer<Boolean> done) {
        Context c = ctx.getApplicationContext();
        worker.execute(() -> {
            String why;
            switching = true;
            try {
                if (HushHelper.ready()) {
                    HushHelper.stop();
                    for (int i = 0; i < 40 && HushHelper.ready(); i++) SystemClock.sleep(50);
                }
                why = Root.startHelper(c);
            } finally {
                switching = false;
            }
            last = why == null ? Result.READY : Result.FAILED;
            lastError = why == null ? "" : why;
            if (why == null) {
                new Prefs(c).root(true);
                cancelNotice(c);
                Events.add(c, Events.INFO, "Skipping now starts with root: no Wireless debugging needed");
            } else {
                Events.add(c, Events.INFO, "Skipping helper didn't start with root: " + why);
                if (!HushHelper.ready() && wanted(c)) start(c, true);   // back to Wireless debugging
            }
            main.post(() -> done.accept(why == null));
        });
    }

    // Issue #13: Hush 2.0.6 and older, when turned off, left Spotify's background-audio ops in a mode
    // Android treats as denied, so Spotify stayed silent until Hush was turned on again. With Hush
    // off its helper is not started, so nothing would undo that. Once, with Hush off and the phone
    // set up (paired or root), Hush starts its helper quietly to put them right. Wireless debugging
    // is switched on for this only where Hush may switch it (as after an in-app update), and
    // switched off again right after. Without Wi-Fi, or if the start fails, it tries again the next
    // time Hush starts. When Hush is on, turning it on already allows them.
    private static void repairAudioOnce(Context c) {
        Prefs p = new Prefs(c);
        if (p.enabled() || p.audioRepaired() || !supported() || !(p.paired() || p.root()) || booting) return;
        worker.execute(() -> {
            if (new Prefs(c).enabled() || new Prefs(c).audioRepaired()) return;
            boolean wasOn = debuggingOn(c);
            if (!HushHelper.ready()) {
                Result r;
                boolean userHadItOn = new Prefs(c).debuggingWasOn();   // this start is not the user's choice
                synchronized (HelperControl.class) { r = startLocked(c, canToggleDebugging(c)); }   // quiet: no failure event
                new Prefs(c).debuggingWasOn(userHadItOn);
                if (r != Result.READY) {
                    if (!wasOn && debuggingOn(c)) setDebugging(c, false);
                    return;
                }
            }
            // Playing right now: audible at once, and Android's default once Spotify stops (as when
            // Hush is turned off). Otherwise Android's default now.
            if (AdWatcher.spotifyPlaying()) { Shell.run(Commands.ALLOW_AUDIO); BackgroundAudio.resetWhenIdle(); }
            else Shell.run(Commands.RESET_AUDIO);
            new Prefs(c).audioRepaired(true);
            Events.add(c, Events.INFO, "Spotify's audio settings were put back to normal");
            // Leave Wireless debugging as the user had it (Hush is off: its helper is not needed).
            if (!wasOn && debuggingOn(c)) setDebugging(c, false);
        });
    }

    // Starts the helper in the background unless a start is already queued.
    static void ensure(Context ctx, boolean mayEnable, boolean notifyOnFailure) {
        Context c = ctx.getApplicationContext();
        if (pending) return;
        pending = true;
        worker.execute(() -> {
            pending = false;
            turnedOn = false;
            Result r = start(c, mayEnable);
            if (r != Result.READY && notifyOnFailure) notifyStopped(c, r);
            // Hush switched Wireless debugging on just for this start: switch it off again where the
            // phone passed the test (never when the user turned it on).
            Prefs p = new Prefs(c);
            if (r == Result.READY && turnedOn && p.autoRestart() && Prefs.TEST_SAFE.equals(p.phoneTest())) keepDebuggingOff(c);
        });
    }

    // ---- events ----

    static int bootCount(Context c) {
        return Settings.Global.getInt(c.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    private static void onConnected(Context c) {
        cancelNotice(c);
        new Prefs(c).helperBoot(bootCount(c));
        worker.execute(() -> {
            // Background audio for the new backend, and the permission that lets Hush switch
            // Wireless debugging itself later (granted only to Hush, once).
            BackgroundAudio.apply(c);
            if (Build.VERSION.SDK_INT >= 33 && !canToggleDebugging(c)) Shell.run(Commands.GRANT_SECURE_SETTINGS, c.getPackageName());
            keepRunningOffWifi(c);
            // Spotify left muted (e.g. Hush was stopped mid-ad in the car, or the phone restarted):
            // undo it now that Hush can, unless an ad is playing right now.
            if (!AdWatcher.inBreak()) Hush.unmuteIfNeeded(c);
            Prefs p = new Prefs(c);
            if (p.checkCopies() && p.copiesChecked() != BuildConfig.VERSION_CODE) {
                p.copiesChecked(BuildConfig.VERSION_CODE);
                UpdateCopies.removeIfAny(c);
            }
            p.checkCopies(false);
            SpotifyBackground.ensureAllowed(c);   // before the first skip, not after it
            Xiaomi.allowAutostart(c);
            AdWatcher.ensureConnected(c);
            // "Restart without Wi-Fi": a reboot closed adb over TCP again. Last, as it restarts the
            // helper; once per process, so a phone where it fails is not retried at every start.
            if (p.adbTcp() && !p.root() && tcpPort(c) == 0 && !tcpTried) { tcpTried = true; openTcp(c); }
        });
    }

    // ---- adb over TCP ("Restart without Wi-Fi") ----

    // The port adbd listens on for adb over TCP: Hush's own, else 5555 (`adb tcpip 5555` by the
    // user); 0 for neither. Listening means binding to it fails; unlike a connection, this does not
    // touch adbd.
    static int tcpPort(Context c) {
        int own = new Prefs(c).tcpPort();
        return own > 0 && AdbMdns.inUse(own) ? own : AdbMdns.inUse(ADB_TCP_PORT) ? ADB_TCP_PORT : 0;
    }

    // Opting in or out in Settings. done gets null, or why adb over TCP could not be switched.
    static void adbTcpChanged(Context ctx, boolean on, java.util.function.Consumer<String> done) {
        Context c = ctx.getApplicationContext();
        new Prefs(c).adbTcp(on);
        worker.execute(() -> {
            String why = on ? openTcp(c) : closeTcp(c);
            main.post(() -> done.accept(why));
        });
    }

    // Hush opens adb over TCP with adbd's own `tcpip:` service (what `adb tcpip` sends) over
    // Wireless debugging, so once per reboot on Wi-Fi: the shell may not set adbd's TCP port (only
    // init, adbd and system_server may). Never where adb would let anyone in without a key: that
    // turns the option off. Returns null, or why not.
    private static String openTcp(Context c) {
        if (tcpPort(c) > 0) return null;
        if (!onWifi(c)) return "no Wi-Fi";
        boolean wasOn = debuggingOn(c);
        if (!wasOn && !setDebugging(c, true)) return "Wireless debugging is off";
        int via = AdbMdns.find(c, AdbMdns.TLS_CONNECT, wasOn ? 4000 : 10000);
        int port = newTcpPort();
        new Prefs(c).tcpPort(port);   // before the switch, which restarts the helper over it
        String why = via <= 0 ? "Wireless debugging port not found" : switchTcp(c, via, port, true);
        // Back as the user had it, unless that stops adbd (USB debugging off too) and the helper with it.
        if (!wasOn && usbDebuggingOn(c)) setDebugging(c, false);
        if (why != null && why.startsWith(NO_KEY)) new Prefs(c).adbTcp(false);
        Events.add(c, Events.INFO, why == null
                ? "Opened adb over TCP (port " + port + ") until the next reboot, so skipping restarts without Wi-Fi"
                : "Couldn't open adb over TCP: " + why);
        return why;
    }

    // A random port, not 5555: scanners and adb worms try 5555 (a scan of the phone finds any port).
    // Below Linux's ephemeral range (32768 on), so no outgoing connection can hold it.
    private static int newTcpPort() {
        int port = 0;
        for (int i = 0; i < 20 && (port == 0 || AdbMdns.inUse(port)); i++)
            port = java.util.concurrent.ThreadLocalRandom.current().nextInt(10000, 32768);
        return port;
    }

    // Off again: adbd's `usb:` service (what `adb usb` sends) closes the port at once.
    private static String closeTcp(Context c) {
        int port = tcpPort(c);
        if (port == 0) return null;
        String why = switchTcp(c, port, port, false);
        Events.add(c, Events.INFO, why == null ? "Closed adb over TCP" : "Couldn't close adb over TCP: " + why);
        return why;
    }

    private static final String KEY_PROPS = "getprop ro.boot.verifiedbootstate; getprop ro.debuggable; getprop ro.adb.secure";

    // adbd's own rule (adb/daemon/main.cpp): with an unlocked bootloader or a debuggable build, adb
    // asks for a key only if ro.adb.secure says so, and lets anyone in if it is missing. Takes what
    // KEY_PROPS prints; anything unreadable counts as no key.
    static boolean asksForKey(String props) {
        String[] v = props.split("\n", -1);
        if (v.length < 3) return false;
        boolean relaxed = "orange".equals(v[0].trim()) || "1".equals(v[1].trim());
        return !relaxed || java.util.Arrays.asList("1", "y", "yes", "on", "true").contains(v[2].trim());
    }

    // Sends one of adbd's restart services (`tcpip:<port>`, or `usb:`) over the adb port `via` and
    // waits for `port` to open or close. adbd restarts, which ends the helper (it runs in adbd's
    // process group), so the helper is started again right after, the usual way (over the new port
    // first). Opening makes sure adb asks for a key: by adbd's rule first, then by asking adbd, in
    // case a build differs; a port that lets anyone in is closed again at once.
    private static String switchTcp(Context c, int via, int port, boolean open) {
        switching = true;
        try {
            // One service per connection: adbd can close a shell twice, and a second service on the
            // same connection would take that for its answer.
            if (open) {
                try (AdbConnection adb = AdbConnection.open(AdbKey.get(c), "127.0.0.1", via, false)) {
                    if (!asksForKey(adb.shell(KEY_PROPS))) return NO_KEY;
                }
            }
            try (AdbConnection adb = AdbConnection.open(AdbKey.get(c), "127.0.0.1", via, false)) {
                restartAdbd(adb, open ? "tcpip:" + port : "usb:");
            }
            String why = awaitTcp(port, open);
            if (why == null && open) {
                try (AdbConnection adb = AdbConnection.open(AdbKey.get(c), "127.0.0.1", port, false)) {
                    if (!adb.keyChecked()) {
                        restartAdbd(adb, "usb:");
                        why = awaitTcp(port, false) == null ? NO_KEY : NO_KEY + "; restart the phone to close port " + port;
                    }
                } catch (AdbConnection.NotPairedException asked) {}   // it asked for a key, as it should
            }
            for (int i = 0; i < 40 && HushHelper.ready(); i++) SystemClock.sleep(50);   // ends with adbd
            return why;
        } catch (Exception e) {
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        } finally {
            switching = false;
            if (!HushHelper.ready() && wanted(c)) {
                Result r = start(c, true);
                if (r != Result.READY) notifyStopped(c, r);
            }
        }
    }

    private static void restartAdbd(AdbConnection adb, String service) {
        try { adb.service(service); }
        catch (java.io.IOException restarted) {}   // adbd can restart before it answers
    }

    private static String awaitTcp(int port, boolean open) {
        for (int i = 0; i < 100 && AdbMdns.inUse(port) != open; i++) SystemClock.sleep(100);
        return AdbMdns.inUse(port) == open ? null : "adb didn't switch";
    }

    // Android switches Wireless debugging off when Wi-Fi drops. With USB debugging off too, Android
    // then stops its debugging service and every process it started, Hush's helper included, and
    // the helper can only be started again on Wi-Fi: on mobile data ads would be muted. So while
    // the user has chosen Skip, Hush turns USB debugging on (once; it stays on) and says so in
    // Recent activity.
    static void keepRunningOffWifiAsync(Context ctx) {
        Context c = ctx.getApplicationContext();
        worker.execute(() -> keepRunningOffWifi(c));
    }

    // Returns true if USB debugging is on (it was, or Hush turned it on), i.e. the helper survives
    // Wireless debugging going off.
    static boolean keepRunningOffWifi(Context c) {
        if (!Shell.ready() || new Prefs(c).root()) return false;   // a helper started with root needs no debugging
        String state = Shell.run(Commands.USB_DEBUGGING_STATE).trim();
        if (!"0".equals(state)) return "1".equals(state);
        Prefs p = new Prefs(c);
        if (!p.enabled() || !Prefs.MODE_RESTART.equals(p.mode())) return false;
        // Hush's own permission first (the one it switches Wireless debugging with): Xiaomi refuses
        // the helper's command unless "USB debugging (Security settings)" is on, but keeps letting
        // Hush use a permission granted while it was on (measured on HyperOS 2).
        if (canToggleDebugging(c)) {
            try { Settings.Global.putInt(c.getContentResolver(), Settings.Global.ADB_ENABLED, 1); }
            catch (SecurityException ignored) {}
        }
        if (!"1".equals(Shell.run(Commands.USB_DEBUGGING_STATE).trim())) Shell.run(Commands.USB_DEBUGGING_ON);
        if (!"1".equals(Shell.run(Commands.USB_DEBUGGING_STATE).trim())) return false;
        Events.add(c, Events.INFO, "Turned on USB debugging, so skipping keeps working when Wi-Fi is off");
        return true;
    }

    private static void onDied(Context c) {
        if (!wanted(c) || phoneTestRunning || switching) return;
        long now = SystemClock.elapsedRealtime();
        Prefs p = new Prefs(c);
        // USB and Wireless debugging both off: Android stopped adbd on purpose, and the helper with
        // it. Not a crash, so not counted (someone who switches USB debugging off now and then would
        // otherwise hit the limit); it comes back when either is switched on (see init). A helper
        // started with root does not depend on adbd, so its deaths always count.
        boolean adbdStopped = !usbDebuggingOn(c) && !debuggingOn(c) && !p.root();
        if (!adbdStopped) synchronized (restarts) {
            while (!restarts.isEmpty() && now - restarts.peekFirst() > WINDOW) restarts.pollFirst();
            if (restarts.size() >= MAX_RESTARTS) {
                if (Prefs.TEST_SAFE.equals(p.phoneTest()) && !debuggingOn(c) && !p.root()) {
                    // The phone passed the test once but now keeps stopping the helper while
                    // Wireless debugging is off (e.g. after a system update): leave it on from now on.
                    p.phoneTest(Prefs.TEST_NEEDS_ON);
                    Events.add(c, Events.INFO, "This phone now needs Wireless debugging on to keep skipping ready");
                    restarts.clear();
                } else {
                    Events.add(c, Events.FAIL, "Skipping helper keeps stopping; ads are muted until it is fixed");
                    notifyStopped(c, Result.FAILED);
                    return;
                }
            }
            restarts.addLast(now);
        }
        boolean auto = p.autoRestart() && canToggleDebugging(c) && !p.root();
        worker.execute(() -> {
            SystemClock.sleep(1000);
            Result r = start(c, auto);
            if (r == Result.READY) {
                Events.add(c, Events.INFO, "Skipping helper restarted");
                if (auto && Prefs.TEST_SAFE.equals(p.phoneTest())) keepDebuggingOff(c);
            } else {
                notifyStopped(c, r);
            }
        });
    }

    // Hush's process starts after a reboot, or after an update (which also ends the old helper).
    // Called both when the process starts (init) and on BOOT_COMPLETED; the second call finds the
    // helper ready (or a start already running) and does nothing.
    static void onBoot(Context ctx) {
        Context c = ctx.getApplicationContext();
        Prefs up = new Prefs(c);
        if (up.updating() && up.copiesChecked() != BuildConfig.VERSION_CODE) up.checkCopies(true);   // see UpdateCopies
        repairAudioOnce(c);
        if (!wanted(c) || HushHelper.ready() || booting) return;
        Prefs p = new Prefs(c);
        if (p.root()) {   // root: start at once, there is nothing to wait for
            p.updating(false);
            booting = true;
            worker.execute(() -> {
                try {
                    Result r = start(c, false);
                    if (r != Result.READY) notifyStopped(c, r);
                } finally { booting = false; }
            });
            return;
        }
        if (p.updating() && canToggleDebugging(c) && onWifi(c)) {
            // Hush just updated itself (the user tapped Update): bring skipping back the same way as
            // the automatic restart, and leave Wireless debugging as it was before.
            p.updating(false);
            boolean wasOn = debuggingOn(c);
            booting = true;
            worker.execute(() -> {
                try {
                    Result r = start(c, true);
                    if (r != Result.READY) notifyStopped(c, r);
                    else if (!wasOn) keepDebuggingOff(c);
                } finally { booting = false; }
            });
            return;
        }
        p.updating(false);
        // adb over TCP needs no Wi-Fi (start() tries it first); it is open only until a reboot, so
        // this is Hush's process starting again (a cleaner, a crash, an update) on mobile data.
        if (!onWifi(c) && tcpPort(c) > 0) { ensure(c, false, true); return; }
        // Without Wi-Fi the helper cannot start (Android runs Wireless debugging only on Wi-Fi), so
        // that is the reason to give, not "Wireless debugging is off": tapping could not help then.
        // Hush resumes by itself when Wi-Fi is back. Said in Recent activity too, as start() does.
        if (!onWifi(c)) {
            if (!"no Wi-Fi".equals(lastLogged))   // once per reason, as in start()
                Events.add(c, Events.INFO, "Skipping helper didn't start: no Wi-Fi (it starts only on Wi-Fi; ads are muted until Wi-Fi is back)");
            lastLogged = "no Wi-Fi";
            if (p.autoRestart() && canToggleDebugging(c)) waitForWifi(c);
            else notifyStopped(c, Result.NO_WIFI);   // also waits for Wi-Fi
        } else if (p.autoRestart() && canToggleDebugging(c)) {
            booting = true;
            worker.execute(() -> { try { autoStart(c); } finally { booting = false; } });
        } else if (debuggingOn(c)) {
            ensure(c, false, true);
        } else {
            if (!"Wireless debugging is off".equals(lastLogged))
                Events.add(c, Events.INFO, "Skipping helper didn't start: Wireless debugging is off");
            lastLogged = "Wireless debugging is off";
            notifyStopped(c, Result.DEBUGGING_OFF);
        }
    }

    // Opt-in automatic restart: turn Wireless debugging on, start, then apply the per-phone result.
    private static void autoStart(Context c) {
        Result r = start(c, true);
        if (r != Result.READY) { notifyStopped(c, r); return; }
        Prefs p = new Prefs(c);
        String test = p.phoneTest();
        if (Prefs.TEST_SAFE.equals(test)) keepDebuggingOff(c);
        else if (Prefs.TEST_NONE.equals(test)) phoneTest(c);
    }

    // The per-phone test: does the helper keep running here with Wireless debugging off?
    static void phoneTest(Context c) {
        Prefs p = new Prefs(c);
        if (!HushHelper.ready() || !canToggleDebugging(c)) return;
        keepRunningOffWifi(c);   // with USB debugging on, the helper survives Wireless debugging going off
        phoneTestRunning = true;
        boolean alive = true;
        try {
            setDebugging(c, false);
            for (int i = 0; i < 20 && alive; i++) {   // 10 s
                SystemClock.sleep(500);
                if (debuggingOn(c)) setDebugging(c, false);   // switched on again meanwhile (see keepDebuggingOff)
                alive = HushHelper.ping() != null;
            }
        } finally {
            phoneTestRunning = false;
        }
        if (alive) {
            p.phoneTest(Prefs.TEST_SAFE);
            Events.add(c, Events.INFO, "This phone keeps skipping ready with Wireless debugging off");
        } else {
            p.phoneTest(Prefs.TEST_NEEDS_ON);
            Events.add(c, Events.INFO, "This phone needs Wireless debugging on to keep skipping ready");
            Result r = start(c, true);
            if (r != Result.READY) notifyStopped(c, r);
        }
    }

    // Opting in from Settings: run the test now, so the user sees the result at once. Opting out
    // forgets the result, so switching it off and on again is how a user asks for a new test (Hush
    // never re-tests by itself).
    static void autoRestartChanged(Context ctx, boolean on) {
        Context c = ctx.getApplicationContext();
        Prefs p = new Prefs(c);
        p.autoRestart(on);
        if (!on) p.phoneTest(Prefs.TEST_NONE);
        if (!on || !HushHelper.ready()) return;
        if (Prefs.TEST_NONE.equals(p.phoneTest())) worker.execute(() -> phoneTest(c));
        else if (Prefs.TEST_SAFE.equals(p.phoneTest())) worker.execute(() -> keepDebuggingOff(c));
    }

    // Wi-Fi is back after the helper could not start without it (Android starts Wireless debugging
    // only on Wi-Fi): try again, as after a boot.
    private static void onWifiBack(Context c) {
        if (!wanted(c) || HushHelper.ready()) return;
        Prefs p = new Prefs(c);
        if (p.autoRestart() && canToggleDebugging(c)) { autoStart(c); }
        else {
            SystemClock.sleep(3000);   // Wireless debugging, if on, needs a moment on the new network
            // Some phones (Xiaomi) switch Wireless debugging off when Wi-Fi drops and leave it off.
            // If it was on when the helper last started (the user's setting), Hush puts it back.
            Result r = start(c, p.debuggingWasOn() && canToggleDebugging(c));
            if (r != Result.READY) notifyStopped(c, r);
        }
        if (HushHelper.ready()) Events.add(c, Events.INFO, "Wi-Fi is back: skipping resumed");
    }

    private static synchronized void waitForWifi(Context c) {
        if (wifiWait != null) return;
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        wifiWait = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network n) {
                synchronized (HelperControl.class) {
                    if (wifiWait == null) return;
                    try { cm.unregisterNetworkCallback(this); } catch (RuntimeException ignored) {}
                    wifiWait = null;
                }
                worker.execute(() -> onWifiBack(c));
            }
        };
        try {
            cm.registerNetworkCallback(new NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), wifiWait);
        } catch (RuntimeException e) {
            wifiWait = null;
        }
    }

    // ---- notice ----

    // One notification when skipping cannot run through the helper. The tap resumes: it turns
    // Wireless debugging on if Hush may, or opens the setup screen.
    static void notifyStopped(Context c, Result r) {
        if (r == null || r == Result.READY) return;
        if (!wanted(c) && r != Result.NOT_PAIRED) return;
        int text;
        boolean tapResumes = false;
        switch (r) {
            case NOT_PAIRED: text = R.string.helper_notice_pair; break;
            case NO_WIFI: text = R.string.helper_notice_wifi; waitForWifi(c); break;
            case DEBUGGING_OFF:
                tapResumes = canToggleDebugging(c);
                text = tapResumes ? R.string.helper_notice_resume : R.string.helper_notice_debugging;
                break;
            default: text = new Prefs(c).root() ? R.string.helper_notice_root : R.string.helper_notice_fix; break;
        }
        PendingIntent tap = tapResumes
                ? PendingIntent.getBroadcast(c, 4, new Intent(c, Hush.Receiver.class).setAction(Hush.ACTION_RESUME), PendingIntent.FLAG_IMMUTABLE)
                : PendingIntent.getActivity(c, 5, new Intent(c, HelperSetupActivity.class), PendingIntent.FLAG_IMMUTABLE);
        String body = c.getString(text);
        c.getSystemService(NotificationManager.class).notify(Hush.NOTIF_HELPER, new Notification.Builder(c, Hush.CH_ALERT)
                .setSmallIcon(R.drawable.ic_stat_hush).setColor(c.getColor(R.color.accent))
                .setContentTitle(c.getString(R.string.helper_notice_title))
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setContentIntent(tap).setAutoCancel(true).setOnlyAlertOnce(true).build());
    }

    static void cancelNotice(Context c) {
        c.getSystemService(NotificationManager.class).cancel(Hush.NOTIF_HELPER);
    }

    // The notification tap: resume in the background, notify again only if it did not work.
    static void resumeFromNotice(Context ctx, Runnable done) {
        Context c = ctx.getApplicationContext();
        worker.execute(() -> {
            try {
                Result r = start(c, true);
                if (r == Result.READY) {
                    Prefs p = new Prefs(c);
                    if (p.autoRestart() && Prefs.TEST_SAFE.equals(p.phoneTest())) keepDebuggingOff(c);
                } else notifyStopped(c, r);
            } finally {
                done.run();
            }
        });
    }

    // For the diagnostics report: nothing personal, only what helps to fix a problem.
    static String diagnostics(Context c) {
        Prefs p = new Prefs(c);
        int[] ping = HushHelper.ping();
        return "backend: " + (HushHelper.ready() ? "hush-helper v" + (ping == null ? "?" : ping[0]) + (p.root() ? " (root)" : "")
                        : Shell.shizukuReady() ? "shizuku" : "none")
                + "\nroot: " + (p.root() ? "used" : Root.available(c) ? "available, not used" : "no")
                + "\npaired: " + p.paired()
                + "\nauto restart: " + p.autoRestart() + " (can switch debugging: " + canToggleDebugging(c) + ")"
                + "\nper-phone test: " + (p.phoneTest().isEmpty() ? "not run" : p.phoneTest())
                + "\nwireless debugging: " + (debuggingOn(c) ? "on" : "off")
                + "\nadb over TCP: " + (tcpPort(c) > 0 ? "open (port " + tcpPort(c) + ")" : "closed") + (p.adbTcp() ? " (kept open by Hush)" : "")
                + "\nspotify in background: " + (SpotifyBackground.restricted() ? "restricted" : "allowed or unknown")
                + "\nlast start: " + last + (lastError.isEmpty() ? "" : " (" + lastError + ")");
    }
}
