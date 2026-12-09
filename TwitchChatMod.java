package com.example.twitchchat;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Twitch Chat In Game (Fabric, Minecraft 1.21.11, Mojang mappings).
 * Shows your Twitch chat in Minecraft's chat window. Anonymous and read-only.
 *
 * In game: /twitchchat channel <name> | on | off | status
 */
public class TwitchChatMod implements ClientModInitializer {
	public static final String MOD_ID = "twitchchat";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
	private static final int MAX_LEN = 256;

	private static Config config;
	private static IrcClient irc;

	@Override
	public void onInitializeClient() {
		config = Config.load();

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
			dispatcher.register(ClientCommandManager.literal("twitchchat")
				.then(ClientCommandManager.literal("channel")
					.then(ClientCommandManager.argument("name", StringArgumentType.word())
						.executes(ctx -> {
							String name = Config.sanitizeChannel(StringArgumentType.getString(ctx, "name"));
							if (name == null) {
								ctx.getSource().sendError(Component.literal("That doesn't look like a valid Twitch channel name."));
								return 0;
							}
							config.channel = name;
							config.enabled = true;
							config.save();
							connect();
							ctx.getSource().sendFeedback(Component.literal("Twitch chat channel set to #" + name));
							return 1;
						})))
				.then(ClientCommandManager.literal("on").executes(ctx -> {
					if (config.channel.isBlank()) {
						ctx.getSource().sendError(Component.literal("Set a channel first: /twitchchat channel <name>"));
						return 0;
					}
					config.enabled = true;
					config.save();
					connect();
					return 1;
				}))
				.then(ClientCommandManager.literal("off").executes(ctx -> {
					config.enabled = false;
					config.save();
					disconnect();
					ctx.getSource().sendFeedback(Component.literal("Twitch chat disconnected."));
					return 1;
				}))
				.then(ClientCommandManager.literal("status").executes(ctx -> {
					String s = (irc != null && irc.isConnected())
						? "Connected to #" + irc.channel
						: "Not connected (channel: " + (config.channel.isBlank() ? "none" : "#" + config.channel) + ")";
					ctx.getSource().sendFeedback(Component.literal(s));
					return 1;
				}))
			));

		if (config.enabled && !config.channel.isBlank()) connect();
	}

	private static synchronized void connect() {
		disconnect();
		String channel = Config.sanitizeChannel(config.channel);
		if (channel == null) return;
		irc = new IrcClient(channel, TwitchChatMod::onChat, TwitchChatMod::onStatus);
		irc.start();
	}

	private static synchronized void disconnect() {
		if (irc != null) {
			irc.stop();
			irc = null;
		}
	}

	private static void onStatus(String message) {
		show(Component.literal("[Twitch] " + message).withStyle(ChatFormatting.DARK_PURPLE, ChatFormatting.ITALIC));
	}

	private static void onChat(ChatLine line) {
		String text = sanitize(line.text());
		if (text.isEmpty()) return;

		MutableComponent msg = Component.literal("[Twitch] ").withStyle(ChatFormatting.DARK_PURPLE);
		msg.append(Component.literal(line.user()).withStyle(Style.EMPTY.withColor(TextColor.fromRgb(line.color()))));
		if (line.action()) {
			msg.append(Component.literal(" " + text).withStyle(ChatFormatting.GRAY, ChatFormatting.ITALIC));
		} else {
			msg.append(Component.literal(": ").withStyle(ChatFormatting.GRAY));
			msg.append(Component.literal(text).withStyle(ChatFormatting.WHITE));
		}
		show(msg);
	}

	/** Drop control/formatting characters and cap length. */
	private static String sanitize(String s) {
		StringBuilder sb = new StringBuilder(Math.min(s.length(), MAX_LEN));
		for (int i = 0; i < s.length() && sb.length() < MAX_LEN; i++) {
			char c = s.charAt(i);
			if (c == '§' || Character.isISOControl(c)) continue;
			sb.append(c);
		}
		return sb.toString().trim();
	}

	private static void show(Component component) {
		Minecraft mc = Minecraft.getInstance();
		mc.execute(() -> {
			if (mc.level != null) mc.gui.getChat().addMessage(component);
		});
	}

	// ------------------------------------------------------------------ config

	public static final class Config {
		private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
		private static final Pattern VALID_CHANNEL = Pattern.compile("[a-z0-9_]{1,25}");

		public String channel = "";
		public boolean enabled = true;

		private static Path path() {
			return FabricLoader.getInstance().getConfigDir().resolve("twitchchat.json");
		}

		static Config load() {
			Path p = path();
			if (Files.exists(p)) {
				try {
					Config c = GSON.fromJson(Files.readString(p), Config.class);
					if (c != null) return c;
				} catch (Exception e) {
					LOGGER.warn("Could not read config, using defaults", e);
				}
			}
			return new Config();
		}

		void save() {
			try {
				Files.createDirectories(path().getParent());
				Files.writeString(path(), GSON.toJson(this));
			} catch (IOException e) {
				LOGGER.warn("Could not save config", e);
			}
		}

		static String sanitizeChannel(String raw) {
			if (raw == null) return null;
			String c = raw.trim().toLowerCase();
			if (c.startsWith("#")) c = c.substring(1);
			return VALID_CHANNEL.matcher(c).matches() ? c : null;
		}
	}

	// --------------------------------------------------------------- IRC client

	record ChatLine(String user, int color, String text, boolean action) {}

	/** Anonymous, read-only Twitch IRC connection (justinfan nick, no token). */
	static final class IrcClient {
		private static final String HOST = "irc.chat.twitch.tv";
		private static final int PORT = 6697;

		final String channel;
		private final Consumer<ChatLine> sink;
		private final Consumer<String> status;
		private volatile boolean running;
		private volatile boolean connected;
		private volatile Socket socket;
		private Thread thread;

		IrcClient(String channel, Consumer<ChatLine> sink, Consumer<String> status) {
			this.channel = channel;
			this.sink = sink;
			this.status = status;
		}

		boolean isConnected() {
			return connected;
		}

		void start() {
			running = true;
			thread = new Thread(this::runLoop, "TwitchChat-IRC");
			thread.setDaemon(true);
			thread.start();
		}

		void stop() {
			running = false;
			connected = false;
			Socket s = socket;
			if (s != null) {
				try { s.close(); } catch (IOException ignored) {}
			}
			if (thread != null) thread.interrupt();
		}

		private void runLoop() {
			long backoffMs = 2000;
			while (running) {
				try {
					connectAndRead();
					backoffMs = 2000;
				} catch (IOException e) {
					if (running) LOGGER.warn("Twitch chat connection lost: {}", e.toString());
				}
				connected = false;
				if (!running) break;
				status.accept("Disconnected, retrying in " + (backoffMs / 1000) + "s...");
				try {
					Thread.sleep(backoffMs);
				} catch (InterruptedException e) {
					break;
				}
				backoffMs = Math.min(backoffMs * 2, 60_000);
			}
		}

		private void connectAndRead() throws IOException {
			SSLSocket s = (SSLSocket) SSLSocketFactory.getDefault().createSocket();
			s.connect(new InetSocketAddress(HOST, PORT), 10_000);
			s.setSoTimeout(6 * 60_000);
			socket = s;

			OutputStream out = s.getOutputStream();
			BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));

			send(out, "CAP REQ :twitch.tv/tags");
			send(out, "PASS SCHMOOPIIE");
			send(out, "NICK justinfan" + (10000 + ThreadLocalRandom.current().nextInt(90000)));
			send(out, "JOIN #" + channel);

			String line;
			while (running && (line = in.readLine()) != null) {
				handleLine(out, line);
			}
		}

		private static void send(OutputStream out, String line) throws IOException {
			out.write((line + "\r\n").getBytes(StandardCharsets.UTF_8));
			out.flush();
		}

		private void handleLine(OutputStream out, String raw) throws IOException {
			if (raw.startsWith("PING")) {
				send(out, "PONG :tmi.twitch.tv");
				return;
			}

			String rest = raw;
			Map<String, String> tags = new HashMap<>();
			if (rest.startsWith("@")) {
				int sp = rest.indexOf(' ');
				if (sp < 0) return;
				for (String kv : rest.substring(1, sp).split(";")) {
					int eq = kv.indexOf('=');
					if (eq > 0) tags.put(kv.substring(0, eq), kv.substring(eq + 1));
				}
				rest = rest.substring(sp + 1);
			}

			if (!connected && (rest.contains(" 366 ") || rest.contains(" JOIN #"))) {
				connected = true;
				status.accept("Connected to #" + channel);
			}

			int privIdx = rest.indexOf(" PRIVMSG #");
			if (privIdx < 0 || !rest.startsWith(":")) return;
			int bang = rest.indexOf('!');
			if (bang < 0 || bang > privIdx) return;
			String login = rest.substring(1, bang);

			int msgStart = rest.indexOf(" :", privIdx);
			if (msgStart < 0) return;
			String text = rest.substring(msgStart + 2);

			boolean action = false;
			if (text.startsWith("\u0001ACTION ") && text.endsWith("\u0001")) {
				action = true;
				text = text.substring(8, text.length() - 1);
			}

			String name = tags.getOrDefault("display-name", "");
			if (name.isBlank()) name = login;

			int color = 0xAAAAAA;
			String c = tags.get("color");
			if (c != null && c.matches("#[0-9A-Fa-f]{6}")) {
				color = Integer.parseInt(c.substring(1), 16);
			}

			sink.accept(new ChatLine(name, color, text, action));
		}
	}
}
