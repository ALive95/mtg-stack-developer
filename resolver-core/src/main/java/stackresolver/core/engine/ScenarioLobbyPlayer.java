package stackresolver.core.engine;

import forge.ai.LobbyPlayerAi;
import forge.game.Game;
import forge.game.player.Player;
import forge.game.player.PlayerController;

/** A lobby player whose in-game controller is a {@link RecordingController}. */
public final class ScenarioLobbyPlayer extends LobbyPlayerAi {

    private final DecisionLog log;

    public ScenarioLobbyPlayer(final String name, final DecisionLog log) {
        super(name, null);
        this.log = log;
    }

    @Override
    public Player createIngamePlayer(final Game game, final int id) {
        final Player p = new Player(getName(), game, id);
        p.setFirstController(new RecordingController(game, p, this, log));
        return p;
    }

    @Override
    public PlayerController createMindSlaveController(final Player master, final Player slave) {
        return new RecordingController(slave.getGame(), slave, this, log);
    }
}
