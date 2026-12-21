package kr.noteblock.notevocal.release;

import kr.noteblock.notevocal.client.SettingsScreen;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

/** Mod Menu's settings button for NoteVocal. Only Mod Menu loads this class (the "modmenu" entrypoint); the mod runs without it. */
public final class ModMenuCompat implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return SettingsScreen::new;
    }
}
