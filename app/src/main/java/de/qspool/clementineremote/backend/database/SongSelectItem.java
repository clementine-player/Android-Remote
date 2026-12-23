/* This file is part of the Android Clementine Remote.
 * Copyright (C) 2013, Andreas Muttscheller <asfa194@gmail.com>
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

package de.qspool.clementineremote.backend.database;

import android.graphics.Bitmap;

public class SongSelectItem {

    private int mLevel;

    private String[] mSelection;

    private String mUrl = "";

    private String mListTitle = "";

    private String mListSubtitle = "";

    private String mArtist = "";

    private String mAlbum = "";

    private int mTrack;

    private Bitmap mIcon;

    public int getLevel() {
        return mLevel;
    }

    public void setLevel(int level) {
        mLevel = level;
    }

    public String[] getSelection() {
        return mSelection;
    }

    public void setSelection(String[] selection) {
        mSelection = selection;
    }

    public String getUrl() {
        return mUrl;
    }

    public void setUrl(String url) {
        // Keep Clementine's QUrl::toEncoded() string verbatim: URLDecoder turns %23/%3F into
        // URL fragments/queries (#/?) and throws IllegalArgumentException on literal '%' chars.
        this.mUrl = url == null ? "" : url;
    }

    public String getListTitle() {
        return mListTitle;
    }

    public void setListTitle(String listTitle) {
        mListTitle = listTitle;
    }

    public String getListSubtitle() {
        return mListSubtitle;
    }

    public void setListSubtitle(String subtitle) {
        mListSubtitle = subtitle;
    }

    /** The song's artist; for a group, one of its songs'. */
    public String getArtist() {
        return mArtist;
    }

    public void setArtist(String artist) {
        mArtist = artist;
    }

    /** The song's album; for a group, one of its songs'. */
    public String getAlbum() {
        return mAlbum;
    }

    public void setAlbum(String album) {
        mAlbum = album;
    }

    /** For a song, its number on its album; 0 when unknown. */
    public int getTrack() {
        return mTrack;
    }

    public void setTrack(int track) {
        mTrack = track;
    }

    public Bitmap getIcon() {
        return mIcon;
    }

    public void setIcon(Bitmap icon) {
        mIcon = icon;
    }
}
