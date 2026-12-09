# Twitch Chat In Game (Fabric, Minecraft 1.21.11)

Shows your Twitch chat inside Minecraft's normal chat window, so you can read it without alt-tabbing.
It connects anonymously (read-only): no login, no token, and it cannot post to your chat.

## Build
Requires JDK 21.

    gradle wrapper --gradle-version 9.2.0   # first time only, if there's no gradlew yet
    ./gradlew build                          # gradlew.bat build on Windows

The jar is `build/libs/twitchchat-1.0.0.jar`. Put it in your `mods` folder next to Fabric API.
To test in a dev client: `./gradlew runClient`.

## Use
In game:

    /twitchchat channel yourtwitchname
    /twitchchat off
    /twitchchat on
    /twitchchat status

The channel is saved to `config/twitchchat.json` and reconnects automatically on next launch.
Messages appear with a purple [Twitch] tag and each viewer's name color.
Tip: press T (or raise chat opacity/lines in Options > Chat Settings) to scroll back through them.
