

package de.qspool.clementineremote.backend.database;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.util.ArrayList;
import java.util.List;

import de.qspool.clementineremote.R;
import de.qspool.clementineremote.ui.browse.ItemKind;

public abstract class DynamicSongQuery {

    /**
     * The artist songs on compilations are grouped under, by queries that group them so: shown
     * as "Various artists", and listed before the others. It's char(1) in SQL.
     */
    public static final String VARIOUS_ARTISTS = "\u0001";

    protected Context mContext;

    private SQLiteDatabase mDatabase;

    private int mMaxLevels;

    private int mLevel;

    private String[] mSelectedFields;

    private String[] mSelection = new String[] {};

    private String mSort;

    abstract protected String[] getSelectedFields();
    abstract protected String getSorting();
    abstract protected String getTable();
    abstract protected SQLiteDatabase getReadableDatabase();
    protected String getHiddenWhere() { return ""; }

    /** The SQL a level's {@code field} stands for: the column of that name, unless overridden. */
    protected String getExpression(String field) { return field; }

    public DynamicSongQuery(Context context) {
        mContext = context;

        mSelectedFields = getSelectedFields();
        mSort = getSorting();

        mMaxLevels = mSelectedFields.length;
    }

    public void openDatabase() {
        mDatabase = getReadableDatabase();
    }

    public void closeDatabase() {
        if (mDatabase != null) {
            mDatabase.close();
            mDatabase = null;
        }
    }

    public int getMaxLevels() {
        return mMaxLevels;
    }

    /** The field the items of a level are grouped by, such as "artist"; "title" for songs. */
    public String getField(int level) {
        return mSelectedFields[level];
    }

    /** What the items of a level are. */
    public ItemKind getKind(int level) {
        if (level == mMaxLevels - 1) {
            return ItemKind.SONG;
        }
        switch (mSelectedFields[level]) {
            case "search_provider":
                return ItemKind.SOURCE;
            case "album":
                return ItemKind.ALBUM;
            case "genre":
                return ItemKind.GENRE;
            case "year":
                return ItemKind.YEAR;
            default:
                return ItemKind.ARTIST;
        }
    }

    /**
     * Whether the item with this selection is an artist with a level between them and their songs,
     * who opens to all their songs instead. Not Various artists, which holds every compilation:
     * its albums have little to do with each other, and there can be very many.
     */
    public boolean opensToSongs(String[] selection) {
        int level = selection.length - 1;
        return level + 1 < mMaxLevels - 1
                && getKind(level) == ItemKind.ARTIST
                && !selection[level].equals(VARIOUS_ARTISTS);
    }

    public Cursor buildQuery(String fromTable) {
        Cursor c1 = null;
        StringBuilder query = new StringBuilder();
        query.append("SELECT ");
        query.append("ROWID as _id"); // _id for ListView

        for (String field : mSelectedFields) {
            query.append(", ");
            query.append(getExpression(field));
        }

        query.append(", cast(filename as TEXT) "); // URL
        query.append(", artist, album, track ");

        query.append(" FROM ");
        query.append(fromTable);

        // Append where clause
        String hiddenWhere = getHiddenWhere();
        if (mSelection.length > 0) {
            query.append(" WHERE ");
            for (int i = 0; i < mSelection.length; i++) {
                query.append(getExpression(mSelectedFields[i]));
                query.append(" = ? ");
                if (i < mSelection.length - 1)
                    query.append(" and ");
            }

            if (!hiddenWhere.isEmpty()) {
                query.append(" and ");
                query.append(hiddenWhere);
            }
        } else if (!hiddenWhere.isEmpty()) {
            query.append(" WHERE ");
            query.append(hiddenWhere);
        }

        // Names in order for the phone's language, whatever their case or accents: Android's
        // SQLite collates LOCALIZED with ICU. Plain SQLite would order them by their bytes, putting
        // "abba" after "ZZ Top", and "Émile" after both. LOCALIZED finds names differing only in
        // case equal, so their bytes then put them in a fixed order: "Apple" before "apple".
        if (isTitleLevel()) {
            query.append(" ORDER BY ");
            query.append(" album COLLATE LOCALIZED, album, disc, track ");
            query.append(mSort);
        } else {
            String field = getExpression(mSelectedFields[mLevel]);
            query.append(" GROUP BY ");
            query.append(field);
            query.append(" ORDER BY ");
            // Various artists first, as Clementine lists them.
            query.append("(" + field + ") IS char(1) DESC, ");
            query.append(field + " COLLATE LOCALIZED " + mSort + ", " + field + " " + mSort);
        }

        try {
            c1 = mDatabase.rawQuery(query.toString(), mSelection);
        } catch (Exception e) {
            System.out.println("DATABASE ERROR " + e);

        }
        return c1;
    }

    /** How many items of {@code kind} are below {@code selection}: its songs, or the next level's. */
    private int countItems(String[] selection, ItemKind kind) {
        int items = 0;

        StringBuilder query = new StringBuilder();
        query.append("SELECT ");
        if (kind == ItemKind.SONG) {
            // By row, as several songs can have the same title.
            query.append(" COUNT(*)");
        } else {
            query.append(" COUNT(DISTINCT(");
            query.append(getExpression(mSelectedFields[selection.length]));
            query.append("))");
        }

        query.append(" FROM ");
        query.append(getTable());

        String hiddenWhere = getHiddenWhere();
        if (selection.length > 0) {
            query.append(" WHERE ");
            for (int i = 0; i < selection.length; i++) {
                query.append(getExpression(mSelectedFields[i]));
                query.append(" = ? ");
                if (i < selection.length - 1)
                    query.append(" and ");
            }
            if (!hiddenWhere.isEmpty()) {
                query.append(" and ");
                query.append(hiddenWhere);
            }
        } else if (!hiddenWhere.isEmpty()) {
            query.append(" WHERE ");
            query.append(hiddenWhere);
        }

        Cursor c = mDatabase.rawQuery(query.toString(), selection);

        if (c != null) {
            // Close even on 0-row results or exceptions to avoid leaking cursors/FDs.
            try {
                if (c.moveToFirst()) {
                    items = c.getInt(0);
                }
            } finally {
                c.close();
            }
        }

        return items;
    }

    private static String nonNullString(Cursor c, int columnIndex) {
        // SQLite NULL columns return null from getString(); coalesce so callers don't NPE.
        String value = c.getString(columnIndex);
        return value != null ? value : "";
    }

    public SongSelectItem fillSongSelectItem(Cursor c) {
        SongSelectItem item = new SongSelectItem();
        String unknownItem = mContext.getString(R.string.unknown);

        String[] values = new String[mSelectedFields.length];
        for (int i=0;i<mSelectedFields.length;i++) {
            values[i] = nonNullString(c, i+1); // 0 is _id, selected fields begin at index 1!
        }

        // Get default fields
        String url = nonNullString(c, mSelectedFields.length+1);
        String artist = nonNullString(c, mSelectedFields.length+2);
        String album = nonNullString(c, mSelectedFields.length+3);

        // Fill the selection and list items
        String[] selection = new String[mLevel+1];
        for (int i=0;i<=mLevel;i++) {
            selection[i] = values[i];
        }

        item.setSelection(selection);
        item.setUrl(url);
        item.setArtist(artist);
        item.setAlbum(album);

        if (selection[mLevel].isEmpty()) {
            item.setListTitle(unknownItem);
        } else if (selection[mLevel].equals(VARIOUS_ARTISTS)) {
            item.setListTitle(mContext.getString(R.string.various_artists));
        } else {
            item.setListTitle(selection[mLevel]);
            if (mSelectedFields[mLevel].equals("year")) {
                item.setListTitle(selection[mLevel] + " - " + album);
            }
        }

        if (isTitleLevel()) {
            item.setListSubtitle((artist.isEmpty() ? unknownItem : artist)
                    + " / " + (album.isEmpty() ? unknownItem : album));
            // Clementine has 0 or -1 for songs without a number.
            item.setTrack(Math.max(0, c.getInt(mSelectedFields.length+4)));
        } else {
            ItemKind below = opensToSongs(selection) ? ItemKind.SONG : getKind(mLevel + 1);
            int count = countItems(selection, below);
            item.setListSubtitle(
                    mContext.getResources().getQuantityString(below.getCounted(),
                            count, count));
        }

        item.setLevel(mLevel);

        return item;
    }

    private boolean isTitleLevel() {
        return mLevel == mMaxLevels-1;
    }

    public Cursor buildQuery() {
        return buildQuery(getTable());
    }

    /**
     * Select the data and returns a list of items
     *
     * @return The list of items
     */
    public List<SongSelectItem> selectData() {
        List<SongSelectItem> itemList = new ArrayList<>();

        Cursor c = buildQuery();

        if (c != null) {
            // Close even on empty results or exceptions to avoid leaking cursors/FDs.
            try {
                if (c.moveToFirst()) {
                    do {
                        itemList.add(fillSongSelectItem(c));
                    } while (c.moveToNext());
                }
            } finally {
                c.close();
            }
        }

        return itemList;
    }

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
}
