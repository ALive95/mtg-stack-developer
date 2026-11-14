/*
 * ScenarioLobbyPlayer.java: the "lobby player" Forge needs to create a player in a game.
 *
 * Who uses it: ScenarioLoader creates one per scenario player. Forge builds the in-game Player
 * from a LobbyPlayer (the identity: name, AI or human); here the in-game player is given a
 * RecordingController, so every decision of that player goes through our DecisionLog.
 */
package stackresolver.core.engine;

import forge.ai.LobbyPlayerAi;
import forge.game.Game;
import forge.game.player.Player;
import forge.game.player.PlayerController;

/**
 * A lobby player whose in-game controller is a {@link RecordingController}. A thin adapter: it
 * subclasses Forge's AI lobby player so the rest of Forge treats our players as AI players.
 */
public final class ScenarioLobbyPlayer extends LobbyPlayerAi {

    /** Shared by all players of the run. */
    private final DecisionLog log;

    /** @param name the player's name in the scenario ("A"); the second argument of super is the AI avatar, not needed here */
    public ScenarioLobbyPlayer(final String name, final DecisionLog log) {
        super(name, null);
        this.log = log;
    }

    // Forge's Game constructor calls this once per registered player: build the Player and plug in our controller.
    @Override
    public Player createIngamePlayer(final Game game, final int id) {
        final Player p = new Player(getName(), game, id);
        // A Player's decisions are made by its "controller"; setFirstController installs ours.
        p.setFirstController(new RecordingController(game, p, this, log));
        return p;
    }
// Used when another player takes control of this one (Mindslaver-type effects).

    @Override
    public PlayerController createMindSlaveController(final Player master, final Player slave) {
        return new RecordingController(slave.getGame(), slave, this, log);
    }
}
