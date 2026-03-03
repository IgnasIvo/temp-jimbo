package net.horsehat;

import dev.arbjerg.lavalink.client.*;
import dev.arbjerg.lavalink.client.event.TrackEndEvent;
import dev.arbjerg.lavalink.client.event.TrackStartEvent;
import dev.arbjerg.lavalink.client.loadbalancing.builtin.VoiceRegionPenaltyProvider;
import dev.arbjerg.lavalink.client.player.Track;
import dev.arbjerg.lavalink.libraries.jda.JDAVoiceUpdateListener;
import io.micronaut.context.event.StartupEvent;
import io.micronaut.runtime.event.annotation.EventListener;
import jakarta.inject.Singleton;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Guild;
import net.dv8tion.jda.api.entities.channel.middleman.AudioChannel;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.cache.CacheFlag;

import java.net.URI;

@Singleton
public class MusicBot extends ListenerAdapter {

    private final BotConfig botConfig;
    private final LavalinkConfig lavalinkConfig;

    private JDA jda;
    private LavalinkClient lavalink;

    public MusicBot(BotConfig botConfig, LavalinkConfig lavalinkConfig) {
        this.botConfig = botConfig;
        this.lavalinkConfig = lavalinkConfig;
    }

    @EventListener
    public void onStartup(StartupEvent event) throws Exception {
        if (botConfig.getToken() == null || botConfig.getToken().isBlank()) {
            throw new IllegalStateException("DISCORD_TOKEN is missing");
        }

        this.lavalink = new LavalinkClient(Helpers.getUserIdFromToken(botConfig.getToken()));
        this.lavalink.getLoadBalancer().addPenaltyProvider(new VoiceRegionPenaltyProvider());

        // Lavalink node (inside same container -> ws://127.0.0.1:2333)
        this.lavalink.addNode(new NodeOptions.Builder()
                .setName(lavalinkConfig.getNodeName())
                .setServerUri(URI.create(lavalinkConfig.getHttpUrl()))
                .setPassword(lavalinkConfig.getPassword())
                .build());

        // Optional: log track events
        this.lavalink.on(TrackStartEvent.class).subscribe(e ->
                System.out.println("Track started: " + e.getTrack().getInfo().getTitle()));
        this.lavalink.on(TrackEndEvent.class).subscribe(e ->
                System.out.println("Track ended: " + e.getTrack().getInfo().getTitle()));

        this.jda = JDABuilder.createDefault(botConfig.getToken())
                .setVoiceDispatchInterceptor(new JDAVoiceUpdateListener(this.lavalink)) // critical wiring :contentReference[oaicite:7]{index=7}
                .enableIntents(GatewayIntent.GUILD_VOICE_STATES)
                .enableCache(CacheFlag.VOICE_STATE)
                .addEventListeners(this)
                .build()
                .awaitReady();

        // Register slash commands globally (simple)
        jda.updateCommands()
                .addCommands(
                        Commands.slash("join", "Join your current voice channel"),
                        Commands.slash("leave", "Leave voice"),
                        Commands.slash("stop", "Stop playback"),
                        Commands.slash("play", "Play from URL or search (SoundCloud etc.)")
                                .addOption(OptionType.STRING, "query", "URL or search text", true)
                )
                .queue();

        System.out.println("Bot ready.");
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        if (event.getGuild() == null) {
            event.reply("Use commands in a server.").setEphemeral(true).queue();
            return;
        }

        switch (event.getName()) {
            case "join" -> join(event);
            case "leave" -> leave(event);
            case "stop" -> stop(event);
            case "play" -> play(event);
            default -> event.reply("Unknown command").setEphemeral(true).queue();
        }
    }

    private void join(SlashCommandInteractionEvent event) {
        var member = event.getMember();
        if (member == null || member.getVoiceState() == null || !member.getVoiceState().inAudioChannel()) {
            event.reply("Join a voice channel first.").setEphemeral(true).queue();
            return;
        }

        AudioChannel channel = (AudioChannel) member.getVoiceState().getChannel();
        // IMPORTANT: DirectAudioController, not Guild#getAudioManager() :contentReference[oaicite:8]{index=8}
        event.getJDA().getDirectAudioController().connect(channel);
        event.reply("Joining: " + channel.getName()).queue();
    }

    private void leave(SlashCommandInteractionEvent event) {
        event.getJDA().getDirectAudioController().disconnect(event.getGuild());
        event.reply("Left voice.").queue();
    }

    private void stop(SlashCommandInteractionEvent event) {
        long guildId = event.getGuild().getIdLong();
        Link link = lavalink.getOrCreateLink(guildId);

        link.updatePlayer(u -> u.setTrack(null).setPaused(false))
                .subscribe(__ -> event.reply("Stopped.").queue(),
                        err -> event.reply("Stop failed: " + err.getMessage()).setEphemeral(true).queue());
    }

    private void play(SlashCommandInteractionEvent event) {
        Guild guild = event.getGuild();
        String query = event.getOption("query").getAsString();

        // Ensure we are in voice. If not, join user's channel automatically.
        if (!guild.getSelfMember().getVoiceState().inAudioChannel()) {
            join(event);
        }

        long guildId = guild.getIdLong();
        Link link = lavalink.getOrCreateLink(guildId);

        event.deferReply(false).queue();

        // If user typed plain text, turn it into a search.
        // With LavaSrc installed, you can use scsearch: for SoundCloud search.
        String identifier = looksLikeUrl(query) ? query : "scsearch:" + query;

        link.loadItem(identifier).subscribe(new FunctionalLoadResultHandler(
                trackLoaded -> {
                    Track track = trackLoaded.getTrack();
                    link.updatePlayer(u -> u.setTrack(track).setVolume(35))
                            .subscribe(__ -> event.getHook().sendMessage("Now playing: " + track.getInfo().getTitle()).queue());
                },
                playlistLoaded -> {
                    var tracks = playlistLoaded.getTracks();
                    if (tracks.isEmpty()) {
                        event.getHook().sendMessage("Playlist had no tracks.").queue();
                        return;
                    }
                    Track first = tracks.get(0);
                    link.updatePlayer(u -> u.setTrack(first).setVolume(35))
                            .subscribe(__ -> event.getHook().sendMessage("Now playing: " + first.getInfo().getTitle()).queue());
                },
                noMatches -> event.getHook().sendMessage("No matches.").queue(),
                () -> event.getHook().sendMessage("Load failed").queue()
        ));
    }

    private static boolean looksLikeUrl(String s) {
        return s.startsWith("http://") || s.startsWith("https://");
    }
}