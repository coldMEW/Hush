package io.coldmew.hush;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import io.coldmew.hush.helper.Commands;
import io.coldmew.hush.helper.HushHelper;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

// Debug builds only. Protected by the DUMP permission, which only the shell (adb) holds.
public class DebugReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        if ("io.coldmew.hush.TEST_PLAY".equals(i.getAction())) {
            // Ways to start one song in Spotify: --es uri spotify:track:X --es how uri|id|search|prepare
            String uri = i.getStringExtra("uri"), how = i.getStringExtra("how");
            android.os.Bundle extras = new android.os.Bundle();
            String ctx = i.getStringExtra("context");
            if (ctx != null) extras.putString("android.media.extra.CONTEXT_URI", ctx);
            for (android.media.session.MediaController mc : c.getSystemService(android.media.session.MediaSessionManager.class)
                    .getActiveSessions(new android.content.ComponentName(c, AdWatcher.class))) {
                if (!Hush.SPOTIFY.equals(mc.getPackageName())) continue;
                android.media.session.MediaController.TransportControls t = mc.getTransportControls();
                if ("id".equals(how)) t.playFromMediaId(uri, extras);
                else if ("search".equals(how)) t.playFromSearch(uri, extras);
                else if ("prepare".equals(how)) t.prepareFromUri(android.net.Uri.parse(uri), extras);
                else t.playFromUri(android.net.Uri.parse(uri), extras);
                Log.i("Hush", "TEST_PLAY " + how + " " + uri + " actions=" + (mc.getPlaybackState() == null ? -1 : mc.getPlaybackState().getActions()));
                break;
            }
        } else if ("io.coldmew.hush.TEST_ON".equals(i.getAction())) {
            // Hush's power button: --ez on false turns it off; --es mode restart|mute|off.
            String mode = i.getStringExtra("mode");
            if (mode != null) new Prefs(c).mode(mode);
            Hush.setEnabled(c, i.getBooleanExtra("on", true));
            Log.i("Hush", "TEST_ON enabled=" + new Prefs(c).enabled() + " mode=" + new Prefs(c).mode());
        } else if ("io.coldmew.hush.TEST_SKIP".equals(i.getAction())) {
            Skipper.debugForcePlaylistFix = i.getBooleanExtra("playlist", false);
            Skipper.debugNoButton = i.getBooleanExtra("nobutton", false);   // test the fallback
            Skipper.debugError = i.getBooleanExtra("error", false);         // test the error recovery
            Skipper.start(c, true);
        } else if ("io.coldmew.hush.TEST_SLEEP".equals(i.getAction())) {
            int m = i.getIntExtra("minutes", 0), s = i.getIntExtra("seconds", 0);
            if (s > 0) SleepTimer.setSeconds(c, s);
            else if (m == 0) SleepTimer.cancel(c); else SleepTimer.set(c, m);
        } else if ("io.coldmew.hush.TEST_PAIR".equals(i.getAction())) {
            // Pairing as the setup screen does it: no extra starts the pairing service; --es code N
            // submits a code as if typed into the notification.
            String code = i.getStringExtra("code");
            if (code == null) PairingService.start(c); else PairingService.submit(c, code);
        } else if ("io.coldmew.hush.TEST_MUTE".equals(i.getAction())) {
            // Hush's own mute and unmute, as during an ad that is muted: --ei seconds N between them.
            int s = i.getIntExtra("seconds", 3);
            new Thread(() -> {
                Hush.muteAd(c);
                Log.i("Hush", "TEST_MUTE muted, mutedByUs=" + new Prefs(c).mutedByUs());
                android.os.SystemClock.sleep(s * 1000L);
                Hush.unmuteIfNeeded(c);
                android.media.AudioManager am = c.getSystemService(android.media.AudioManager.class);
                Log.i("Hush", "TEST_MUTE unmuted, music muted=" + am.isStreamMute(android.media.AudioManager.STREAM_MUSIC)
                        + " volume=" + am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC));
            }, "hush-test-mute").start();
        } else if ("io.coldmew.hush.TEST_USB".equals(i.getAction())) {
            // USB and Wireless debugging off for --ei seconds N, then USB debugging on again, from
            // Hush's own process (adb is gone meanwhile): the helper dies with adbd and has to come
            // back without Wi-Fi. Needs WRITE_SECURE_SETTINGS (the helper grants it).
            int s = i.getIntExtra("seconds", 10);
            new Thread(() -> {
                android.content.ContentResolver r = c.getContentResolver();
                android.provider.Settings.Global.putInt(r, HelperControl.ADB_WIFI, 0);
                android.provider.Settings.Global.putInt(r, android.provider.Settings.Global.ADB_ENABLED, 0);
                android.os.SystemClock.sleep(s * 1000L);
                android.provider.Settings.Global.putInt(r, android.provider.Settings.Global.ADB_ENABLED, 1);
                Log.i("Hush", "TEST_USB USB debugging on again");
            }, "hush-test-usb").start();
        } else if ("io.coldmew.hush.TEST_INSTALL".equals(i.getAction())) {
            // The updater's install step with a local APK (files/test-update.apk, copied in with
            // run-as): marks the update like Updater does, then installs through the helper.
            File apk = new File(c.getFilesDir(), "test-update.apk");
            new Thread(() -> {
                new Prefs(c).updating(true);
                Log.i("Hush", "TEST_INSTALL " + HushHelper.install(apk));
            }, "hush-test-install").start();
        } else if ("io.coldmew.hush.TEST_HELPER".equals(i.getAction())) {
            // Helper status. extras: --ez start true writes a start command to files/helper-start.sh
            // (run it with: adb shell "$(adb shell run-as <pkg> cat files/helper-start.sh)"; the token
            // is never logged); --ez forcestop true times a force-stop of Spotify; --ez stop true
            // stops the helper.
            Log.i("Hush", "HELPER ready=" + HushHelper.ready() + " dev="
                    + android.provider.Settings.Global.getInt(c.getContentResolver(), android.provider.Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, -1)
                    + " wifi=" + HelperControl.onWifi(c) + " debugging=" + HelperControl.debuggingOn(c)
                    + " canToggle=" + HelperControl.canToggleDebugging(c) + " car=" + Car.connected(c)
                    + " projection=" + HushHelper.projection() + " watcher=" + AdWatcher.connected()
                    + " spotifyRemote=" + AdWatcher.spotifyRemote() + " remoteVolume=" + (AdWatcher.remoteSpotify() != null)
                    + "\n" + HelperControl.diagnostics(c) + Xiaomi.diagnostics(c));
            if (i.getBooleanExtra("start", false)) {
                try (FileOutputStream f = new FileOutputStream(new File(c.getFilesDir(), "helper-start.sh"))) {
                    f.write(HushHelper.startCommand(c).getBytes(StandardCharsets.UTF_8));
                    Log.i("Hush", "HELPER start command written");
                } catch (IOException e) { Log.w("Hush", "HELPER start command not written", e); }
            }
            if (HushHelper.ready()) {
                int[] p = HushHelper.ping();
                Log.i("Hush", "HELPER ping version=" + (p == null ? "?" : p[0]) + " pid=" + (p == null ? "?" : p[1]));
                Log.i("Hush", "HELPER is-frozen=" + HushHelper.run(Commands.IS_FROZEN, null));
                Object[] f = HushHelper.front();
                long t = android.os.SystemClock.elapsedRealtime();
                String shellFront = Skipper.frontPackage(HushHelper.run(Commands.FRONT, null));
                Log.i("Hush", "HELPER front direct=" + (f == null ? null : f[0] + " (" + f[1] + " us)")
                        + " shell=" + shellFront + " (" + (android.os.SystemClock.elapsedRealtime() - t) + " ms)");
                if (i.getBooleanExtra("forcestop", false)) {
                    boolean[] d = new boolean[1];
                    long us = HushHelper.forceStopSpotify(d);
                    Log.i("Hush", "HELPER force-stop micros=" + us + " direct=" + d[0]);
                }
                if (i.getBooleanExtra("stop", false)) HushHelper.stop();
            }
        }
    }
}
