package net.horsehat;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.serde.annotation.Serdeable;

@Serdeable
@ConfigurationProperties("bot")
public class BotConfig {
    private String token;
    private boolean guildCommandSync = true;

    public String getToken() { return token; }
    public void setToken(String token) { this.token = token; }

    public boolean isGuildCommandSync() { return guildCommandSync; }
    public void setGuildCommandSync(boolean guildCommandSync) { this.guildCommandSync = guildCommandSync; }
}