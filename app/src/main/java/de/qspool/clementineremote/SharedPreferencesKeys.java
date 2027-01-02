/* This file is part of the Android Clementine Remote.
 * Copyright (C) 2014, Andreas Muttscheller <asfa194@gmail.com>
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
*/

package de.qspool.clementineremote;

public class SharedPreferencesKeys {


    /**
     * Whether the runtime permissions have been asked for. Android stops showing its prompt once
     * one is refused, so the app asks once and leaves it to the connect screen after that.
     */
    public final static String SP_PERMISSIONS_ASKED = "permissions_asked";

    public final static String SP_KEY_IP = "save_clementine_ip";

    /** The network name of the Clementine last connected to, if it was picked from the network. */
    public final static String SP_KEY_NAME = "last_server_name";

    public final static String SP_KEY_AC = "pref_autoconnect";

    public final static String SP_KEY_USE_VOLUMEKEYS = "pref_volumekey";

    public final static String SP_KEY_PORT = "pref_port";

    public final static String SP_LAST_AUTH_CODE = "last_auth_code";

    public final static String SP_LASTFM = "pref_show_lastfm";

    public final static String SP_KEEP_SCREEN_ON = "pref_keep_screen_on";

    public final static String SP_WAKE_LOCK = "pref_wake_lock";

    public final static String SP_LOWER_VOLUME = "pref_lower_volume";

    public final static String SP_CALL_VOLUME = "pref_call_volume";

    public final static String SP_VOLUME_INC = "pref_volume_inc";

    public final static String SP_LIBRARY_GROUPING = "pref_library_grouping";

    public final static String SP_LIBRARY_SORTING = "pref_library_sorting";

    /** What tapping a song does: a SongTap value. */
    public final static String SP_SONG_TAP = "pref_song_tap";

    /** The playlist songs tapped on this phone play from (PhonePlaylist), with the Clementine it's in after this. */
    public final static String SP_PHONE_PLAYLIST = "phone_playlist_";

    /** The switch for Wi-Fi only downloads that Download over replaced, read until it's set. */
    public final static String SP_WIFI_ONLY = "pref_dl_wifi_only";

    /** The networks songs download over: a DownloadNetwork value. */
    public final static String SP_DOWNLOAD_NETWORK = "pref_dl_network";

    public final static String SP_DOWNLOAD_DIR = "pref_dl_dir";

    /** The MediaStore volume downloads are saved to, on Android 10 and later. */
    public final static String SP_DOWNLOAD_VOLUME = "pref_dl_volume";

    public final static String SP_DOWNLOAD_OVERRIDE = "pref_dl_override";

    public final static String SP_DOWNLOAD_SAVE_OWN_DIR = "pref_dl_pl_save_own_dir";

    public final static String SP_DOWNLOAD_PLAYLIST_CRT_ARTIST_DIR = "pref_dl_artist_dir";

    public final static String SP_DOWNLOAD_PLAYLIST_CRT_ALBUM_DIR = "pref_dl_album_dir";

    public final static String SP_LIBRARY_IP = "library_ip";

    /** Legacy unordered set of previously connected addresses, migrated into SP_KNOWN_HOSTS. */
    public final static String SP_KNOWN_IP = "known_ips";

    /** Previously connected addresses as a JSON array, most recently used first. */
    public final static String SP_KNOWN_HOSTS = "known_hosts";

    /** Signs the actions saved in Tasker (PluginBundleManager). */
    public final static String SP_TASKER_KEY = "tasker_key";

    /** Whether Clementine may play on this phone (remote streaming). */
    public final static String SP_RENDERER = "pref_renderer";

    /** This install's renderer id, so Clementine recognises the phone when it reconnects. */
    public final static String SP_RENDERER_ID = "renderer_id";

    /** The server_id of the Clementine last connected that syncs, whose rules show offline. */
    public final static String SP_SYNC_SERVER_ID = "sync_server_id";

    /** Whether what's kept on the phone is updated in the background (BackgroundSync). */
    public final static String SP_BACKGROUND_SYNC = "pref_background_sync";

    /** The package name of the app chosen to deliver Clementine's pushes (PushServices). */
    public final static String SP_PUSH_SERVICE = "pref_push_service";
}
