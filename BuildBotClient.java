package pl.buildbot;

import net.fabricmc.api.ClientModInitializer;

public class BuildBotClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        BuildBot.init();
    }
}
