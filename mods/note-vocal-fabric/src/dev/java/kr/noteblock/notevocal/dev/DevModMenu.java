package kr.noteblock.notevocal.dev;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

/** Mod Menu's button for the dev loader: its own status screen (the module's settings live in the module's K menu). Only Mod Menu loads this class. */
public final class DevModMenu implements ModMenuApi {
    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return DevEntry::loaderScreen;
    }
}
