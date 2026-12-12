package org.telegram.utils.server.config;

import android.content.SharedPreferences;

import androidx.annotation.NonNull;

import org.telegram.messenger.FileLog;
import org.telegram.tgnet.TLRPC;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;

/**
 * The keys of one account's help.getAppConfig. Keys are added while the config is being built; apply and load
 * then run on one thread.
 */
public final class ConfigRegistry {
    private final HashMap<String, ConfigEntry> entries = new HashMap<>();
    private final HashSet<String> storageKeys = new HashSet<>();
    private final ArrayList<ConfigEntry> pendingChanges = new ArrayList<>();

    void register(@NonNull ConfigEntry entry) {
        if (entries.containsKey(entry.key())) {
            throw new IllegalStateException("Config key registered twice: " + entry.key());
        }
        if (!storageKeys.add(entry.storageKey())) {
            throw new IllegalStateException("Config storage key used twice: " + entry.storageKey());
        }
        entries.put(entry.key(), entry);
    }

    /**
     * Takes a config from the server: the keys that came get their values, the ones that didn't follow their
     * {@link AbsentPolicy}. Changed values are put into the editor, the caller saves it and then calls
     * {@link #dispatchChanges()}. True when anything changed.
     */
    public boolean apply(@NonNull SharedPreferences.Editor editor, @NonNull TLRPC.TL_jsonObject object) {
        final ArrayList<ConfigEntry> changed = new ArrayList<>();
        final HashSet<ConfigEntry> present = new HashSet<>();

        for (int a = 0, N = object.value.size(); a < N; a++) {
            final TLRPC.TL_jsonObjectValue value = object.value.get(a);
            final ConfigEntry entry = entries.get(value.key);
            if (entry == null || value.value == null) {
                continue;
            }
            present.add(entry);
            if (entry.apply(editor, value.value) && !changed.contains(entry)) {
                changed.add(entry);
            }
        }

        for (ConfigEntry entry : entries.values()) {
            if (!present.contains(entry) && entry.applyAbsent(editor)) {
                changed.add(entry);
            }
        }

        // [MOD] 服务端下发后按设置覆盖上限（写在 apply 内部，保证每次 config 刷新都生效）
        applyLimitOverrides(editor);

        pendingChanges.addAll(changed);
        return !changed.isEmpty();
    }

    // [MOD] 置顶/文件夹类上限：对应设置项「解除置顶上限」
    private static final java.util.Set<String> LIMIT_PINNED_KEYS = new HashSet<>(java.util.Arrays.asList(
            "dialog_filters_limit_default", "dialog_filters_limit_premium",
            "dialog_filters_chats_limit_default", "dialog_filters_chats_limit_premium",
            "dialog_filters_pinned_limit_default", "dialog_filters_pinned_limit_premium",
            "pinned_dialogs_count_max_default", "pinned_dialogs_count_max_premium",
            "saved_dialogs_pinned_limit_default", "saved_dialogs_pinned_limit_premium"
    ));
    // [MOD] 收藏类上限：对应设置项「解除收藏贴纸上限」
    private static final java.util.Set<String> LIMIT_FAVORED_KEYS = new HashSet<>(java.util.Arrays.asList(
            "stickers_faved_limit_default", "stickers_faved_limit_premium",
            "saved_gifs_limit_default", "saved_gifs_limit_premium"
    ));
    private static final int LIMIT_OVERRIDE_VALUE = 1000;

    private void applyLimitOverrides(@NonNull SharedPreferences.Editor editor) {
        applyLimitOverride(editor, LIMIT_PINNED_KEYS, unlimitedPinned());
        applyLimitOverride(editor, LIMIT_FAVORED_KEYS, unlimitedFavored());
    }

    private void applyLimitOverride(@NonNull SharedPreferences.Editor editor, java.util.Set<String> keys, boolean enabled) {
        if (!enabled) {
            return;
        }
        for (ConfigEntry entry : entries.values()) {
            if (keys.contains(entry.key())) {
                editor.putInt(entry.storageKey(), LIMIT_OVERRIDE_VALUE);
            }
        }
    }

    // [MOD] 这两个开关此前只存在于设置页，没有任何代码读取；读取时包一层，避免早期初始化顺序问题
    private static boolean unlimitedPinned() {
        try {
            return tw.nekomimi.nekogram.NekoConfig.unlimitedPinnedDialogs.Bool();
        } catch (Throwable t) {
            FileLog.e(t);
            return false;
        }
    }

    private static boolean unlimitedFavored() {
        try {
            return tw.nekomimi.nekogram.NekoConfig.unlimitedFavedStickers.Bool();
        } catch (Throwable t) {
            FileLog.e(t);
            return false;
        }
    }

    /**
     * Runs the listeners of the keys the last {@link #apply} changed, once the caller saved the editor, so a listener
     * that reads the preferences sees the new values. A listener added to several keys runs once.
     */
    public void dispatchChanges() {
        final LinkedHashSet<Runnable> listeners = new LinkedHashSet<>();
        for (int a = 0, N = pendingChanges.size(); a < N; a++) {
            pendingChanges.get(a).collectListeners(listeners);
        }
        pendingChanges.clear();
        for (Runnable listener : listeners) {
            try {
                listener.run();
            } catch (Exception e) {
                FileLog.e(e);
            }
        }
    }

    /** Reads the saved values of every key. */
    public void load(@NonNull SharedPreferences preferences) {
        for (ConfigEntry entry : entries.values()) {
            entry.load(preferences);
        }
    }
}
