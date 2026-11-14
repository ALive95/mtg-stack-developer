/*
 * RecordingController.java: the "brain" of each player during a run; the place where the app takes over Forge's decisions.
 *
 * Who uses it: ScenarioLobbyPlayer creates one per player when Forge builds the game. Forge
 * calls its methods whenever the rules ask a player to decide something (which cards to sacrifice,
 * "do you want to?", in what order to put triggers on the stack, ...).
 *
 * Forge's abstract class PlayerController has about 113 decision methods, one per kind of choice.
 * PlayerControllerAi (in forge-ai) implements all of them with the computer player's logic. We
 * subclass it and override only the decisions that can matter to a person. Each override has the
 * same shape:
 *   1. call super.xxx(...) to get what the AI would choose (the "default");
 *   2. if decision recording is off (setup, prelude) or the choice is forced (one option, or all
 *      options identical), return the AI's answer;
 *   3. otherwise ask DecisionLog.decide(...), which returns the scenario's next answer, or throws
 *      a question (ask mode), or returns the AI's default (auto mode, listed in the result).
 * Everything not overridden stays the AI's choice (for example how mana is paid).
 *
 * Several methods copy their list argument first ("xxx0"): the AI's code may remove items from
 * the list it is given, and we need the original list to show the options.
 */
package stackresolver.core.engine;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import forge.LobbyPlayer;
import forge.ai.PlayerControllerAi;
import forge.card.ColorSet;
import forge.card.MagicColor;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.card.CounterType;
import forge.game.cost.Cost;
import forge.game.player.DelayedReveal;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.replacement.ReplacementEffect;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.WrappedAbility;
import forge.game.zone.ZoneType;
import forge.util.collect.FCollectionView;

/**
 * The player's controller during a run. Every real choice Forge asks for while the stack resolves
 * goes through {@link DecisionLog#decide}: the scenario's next answer, or a question
 * ({@code needs_input}), or the AI's own choice (which is listed in the result). Choices with only
 * one possible outcome are not asked. During setup and the prelude the AI decides silently.
 */
public class RecordingController extends PlayerControllerAi {

    /** Shared by all players of the run. */
    private final DecisionLog log;

    /**
     * @param game the Forge game
     * @param p    the player this controller decides for
     * @param lp   the lobby player (identity) it belongs to
     * @param log  where decisions are recorded or asked
     */
    public RecordingController(final Game game, final Player p, final LobbyPlayer lp, final DecisionLog log) {
        super(game, p, lp);
        this.log = log;
    }

    // ---- helpers ----------------------------------------------------------------------------------

    /** Name of the card behind a decision, for the question ("Young Pyromancer [pyro]"), or null. */
    private String source(final SpellAbility sa) {
        return sa == null || sa.getHostCard() == null ? null : log.describe(sa.getHostCard());
    }

    /** The text Forge gave for the question, or a fallback when it gave none. */
    private static String prompt(final String p, final String fallback) {
        return p == null || p.isBlank() ? fallback : p;
    }

    /**
     * Choose {@code min..max} of {@code options}; the AI's choice is {@code dflt}. Options are
     * identified by DecisionLog.valueOf (a card's scenario id), so answers can name cards.
     */
    private <T> List<T> pick(final String kind, final SpellAbility sa, final String prompt, final List<T> options,
                             final int min, final int max, final List<T> dflt) {
        final List<DecisionLog.Option> opts = new ArrayList<>();
        final List<String> values = new ArrayList<>();
        for (final T o : options) {
            final String v = log.valueOf(o);
            values.add(v);
            opts.add(new DecisionLog.Option(v, log.describe(o)));
        }
        final List<String> d = new ArrayList<>();
        for (final T o : dflt) {
            d.add(log.valueOf(o));
        }
        final List<String> chosen = log.decide(player.getName(), kind, source(sa), prompt, opts,
                Math.max(0, min), Math.min(max, options.size()), false, d);
        final List<T> out = new ArrayList<>();
        for (final String v : chosen) {
            out.add(options.get(values.indexOf(v)));
        }
        return out;
    }

    /** All of {@code items} in an order; the AI's order is {@code dflt}. */
    private <T> List<T> order(final String kind, final SpellAbility sa, final String prompt, final List<T> items,
                              final List<T> dflt, final java.util.function.Function<T, String> label) {
        final List<DecisionLog.Option> opts = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            opts.add(new DecisionLog.Option(Integer.toString(i + 1), label.apply(items.get(i))));
        }
        final List<String> d = new ArrayList<>();
        for (final T o : dflt) {
            d.add(Integer.toString(items.indexOf(o) + 1));
        }
        final List<String> chosen = log.decide(player.getName(), kind, source(sa), prompt, opts, items.size(), items.size(), true, d);
        final List<T> out = new ArrayList<>();
        for (final String v : chosen) {
            out.add(items.get(Integer.parseInt(v) - 1));
        }
        return out;
    }

    /** One of several items, by number; the AI's choice is {@code dflt}. */
    private <T> T pickOne(final String kind, final SpellAbility sa, final String prompt, final List<T> items, final T dflt,
                          final java.util.function.Function<T, String> label) {
        final List<DecisionLog.Option> opts = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            opts.add(new DecisionLog.Option(Integer.toString(i + 1), label.apply(items.get(i))));
        }
        final String chosen = log.decide(player.getName(), kind, source(sa), prompt, opts, 1, 1, false,
                List.of(Integer.toString(Math.max(0, items.indexOf(dflt)) + 1))).get(0);
        return items.get(Integer.parseInt(chosen) - 1);
    }

    /** A yes/no decision; {@code dflt} is the AI's answer. */
    private boolean yesNo(final String kind, final SpellAbility sa, final String prompt, final boolean dflt) {
        final List<String> chosen = log.decide(player.getName(), kind, source(sa), prompt,
                List.of(new DecisionLog.Option("yes", "yes"), new DecisionLog.Option("no", "no")), 1, 1, false,
                List.of(dflt ? "yes" : "no"));
        return chosen.get(0).equals("yes");
    }

    /** An Iterable (Forge's collection types) as a plain list; null gives an empty list. */
    private static <T> List<T> list(final Iterable<T> it) {
        final List<T> l = new ArrayList<>();
        if (it != null) {
            it.forEach(l::add);
        }
        return l;
    }

    // ---- choosing objects ---------------------------------------------------------------------------

    // choose permanents to sacrifice ("sacrifice a creature", Fling-like effects, edicts). The decision is skipped when everything must be sacrificed anyway.
    @Override
    public CardCollectionView choosePermanentsToSacrifice(final SpellAbility sa, final int min, final int max,
                                                          final CardCollectionView validTargets, final String message) {
        final var validTargets0 = new ArrayList<>(list(validTargets)); // the AI may change the list it is given
        final CardCollectionView r = super.choosePermanentsToSacrifice(sa, min, max, validTargets, message);
        if (!log.isEnabled() || (validTargets0.size() <= min && min == max)) {
            return r;
        }
        return new CardCollection(pick("choose permanents to sacrifice", sa, prompt(message, "Sacrifice"), list(validTargets0), min, max, list(r)));
    }

    // Choose permanents to destroy when the effect picks them on resolution (not as targets).
    @Override
    public CardCollectionView choosePermanentsToDestroy(final SpellAbility sa, final int min, final int max,
                                                        final CardCollectionView validTargets, final String message) {
        final var validTargets0 = new ArrayList<>(list(validTargets)); // the AI may change the list it is given
        final CardCollectionView r = super.choosePermanentsToDestroy(sa, min, max, validTargets, message);
        if (!log.isEnabled() || (validTargets0.size() <= min && min == max)) {
            return r;
        }
        return new CardCollection(pick("choose permanents to destroy", sa, prompt(message, "Destroy"), list(validTargets0), min, max, list(r)));
    }

    // Generic "choose cards" step of an effect (look at the top N, pick one, ...). Optional choices may pick none.
    @Override
    public CardCollectionView chooseCardsForEffect(final CardCollectionView sourceList, final SpellAbility sa, final String title,
                                                   final int min, final int max, final boolean isOptional, final Map<String, Object> params) {
        final var sourceList0 = new ArrayList<>(list(sourceList)); // the AI may change the list it is given
        final CardCollectionView r = super.chooseCardsForEffect(sourceList, sa, title, min, max, isOptional, params);
        if (!log.isEnabled() || (sourceList0.size() <= min && !isOptional && min == max)) {
            return r;
        }
        return new CardCollection(pick("choose cards", sa, prompt(title, "Choose cards"), list(sourceList0), isOptional ? 0 : min, max, list(r)));
    }

    // Choose one object (a card, a player, a spell) for an effect, such as "choose a creature an opponent controls".
    @Override
    public <T extends GameEntity> T chooseSingleEntityForEffect(final FCollectionView<T> optionList, final DelayedReveal delayedReveal,
                                                                final SpellAbility sa, final String title, final boolean isOptional,
                                                                final Player targetedPlayer, final Map<String, Object> params) {
        final var optionList0 = new ArrayList<>(list(optionList)); // the AI may change the list it is given
        final T r = super.chooseSingleEntityForEffect(optionList, delayedReveal, sa, title, isOptional, targetedPlayer, params);
        if (!log.isEnabled() || (optionList0.size() <= 1 && !isOptional)) {
            return r;
        }
        final List<T> chosen = pick("choose one", sa, prompt(title, "Choose one"), list(optionList0), isOptional ? 0 : 1, 1,
                r == null ? List.of() : List.of(r));
        return chosen.isEmpty() ? null : chosen.get(0);
    }

    // Same for several objects at once.
    @Override
    public <T extends GameEntity> List<T> chooseEntitiesForEffect(final FCollectionView<T> optionList, final int min, final int max,
                                                                  final DelayedReveal delayedReveal, final SpellAbility sa, final String title,
                                                                  final Player targetedPlayer, final Map<String, Object> params) {
        final var optionList0 = new ArrayList<>(list(optionList)); // the AI may change the list it is given
        final List<T> r = super.chooseEntitiesForEffect(optionList, min, max, delayedReveal, sa, title, targetedPlayer, params);
        if (!log.isEnabled() || (optionList0.size() <= min && min == max)) {
            return r;
        }
        return pick("choose several", sa, prompt(title, "Choose"), list(optionList0), min, max, r == null ? List.of() : r);
    }

    // Choose one spell or ability among several, when an effect picks among spells or abilities on resolution.
    @Override
    public SpellAbility chooseSingleSpellForEffect(final List<SpellAbility> spells, final SpellAbility sa, final String title,
                                                   final Map<String, Object> params) {
        final var spells0 = new ArrayList<>(list(spells)); // the AI may change the list it is given
        final SpellAbility r = super.chooseSingleSpellForEffect(spells, sa, title, params);
        if (!log.isEnabled() || spells0.size() <= 1) {
            return r;
        }
        return pickOne("choose a spell or ability", sa, prompt(title, "Choose one"), spells0, r,
                x -> log.describe(x) + ": " + log.clean(x.getDescription()));
    }

    // Discard choices ("discard a card"): not asked when the cards are all the same.
    @Override
    public CardCollection chooseCardsToDiscardFrom(final Player p, final SpellAbility sa, final CardCollection validCards,
                                                   final int min, final int max, final CardCollectionView visibleToChooser) {
        final var validCards0 = new ArrayList<>(list(validCards)); // the AI may change the list it is given
        final CardCollection r = super.chooseCardsToDiscardFrom(p, sa, validCards, min, max, visibleToChooser);
        if (!log.isEnabled() || (validCards0.size() <= min && min == max) || sameNames(validCards0)) {
            return r;
        }
        return new CardCollection(pick("choose cards to discard", sa, "Discard " + (min == max ? min : min + " to " + max),
                list(validCards0), min, max, list(r)));
    }

    /** All the same card (or all unknown): which one is chosen makes no difference. */
    private static boolean sameNames(final Iterable<Card> cards) {
        String n = null;
        for (final Card c : cards) {
            if (n != null && !n.equals(c.getName())) {
                return false;
            }
            n = c.getName();
        }
        return true;
    }

    // "Search your library/graveyard for a card and put it in a zone"; not asked when there is a single candidate or all are identical.
    @Override
    public Card chooseSingleCardForZoneChange(final ZoneType destination, final List<ZoneType> origin, final SpellAbility sa,
                                              final CardCollection fetchList, final DelayedReveal delayedReveal,
                                              final String selectPrompt, final boolean isOptional, final Player decider) {
        final var fetchList0 = new ArrayList<>(list(fetchList)); // the AI may change the list it is given
        final Card r = super.chooseSingleCardForZoneChange(destination, origin, sa, fetchList, delayedReveal, selectPrompt, isOptional, decider);
        if (!log.isEnabled() || ((fetchList0.size() <= 1 || sameNames(fetchList0)) && !isOptional)) {
            return r;
        }
        final List<Card> chosen = pick("choose a card to move", sa, prompt(selectPrompt, "Choose a card"), list(fetchList0),
                isOptional ? 0 : 1, 1, r == null ? List.of() : List.of(r));
        return chosen.isEmpty() ? null : chosen.get(0);
    }

    // ---- yes / no -------------------------------------------------------------------------------------

    // "You may ..." and other confirmations of an effect.
    @Override
    public boolean confirmAction(final SpellAbility sa, final PlayerActionConfirmMode mode, final String message,
                                 final List<String> options, final Card cardToShow, final Map<String, Object> params) {
        final boolean r = super.confirmAction(sa, mode, message, options, cardToShow, params);
        return log.isEnabled() ? yesNo("yes or no", sa, prompt(message, "Do it?"), r) : r;
    }

    // An optional triggered ability ("you may draw a card") when it resolves.
    @Override
    public boolean confirmTrigger(final WrappedAbility wrapper) {
        final boolean r = super.confirmTrigger(wrapper);
        return log.isEnabled() ? yesNo("optional trigger", wrapper, log.clean(wrapper.getStackDescription()), r) : r;
    }

    // An optional replacement effect ("if X would happen, you may instead ...").
    @Override
    public boolean confirmReplacementEffect(final ReplacementEffect replacementEffect, final SpellAbility effectSA,
                                           final GameEntity affected, final String question) {
        final boolean r = super.confirmReplacementEffect(replacementEffect, effectSA, affected, question);
        return log.isEnabled() ? yesNo("optional replacement effect", effectSA, prompt(question, replacementEffect.getDescription()), r) : r;
    }

    // "Unless its controller pays" (Mana Leak, Rhystic Study).
    @Override
    public boolean payCostToPreventEffect(final Cost cost, final SpellAbility sa, final boolean alreadyPaid,
                                          final FCollectionView<Player> allPayers) {
        // Mana is not modelled: when the answer is "yes" the cost counts as paid, nothing is tapped.
        // The AI's own answer would pay for real, so in that case it is only used when nothing else decides.
        if (!log.isEnabled() || !log.answersOrAsks()) {
            final boolean r = super.payCostToPreventEffect(cost, sa, alreadyPaid, allPayers);
            if (log.isEnabled()) {
                log.add(new DecisionLog.Decision(player.getName(), "pay " + cost.toSimpleString() + "?", source(sa), null, r ? "yes" : "no"));
            }
            return r;
        }
        return yesNo("pay " + cost.toSimpleString() + "?", sa, "Pay " + cost.toSimpleString() + "? (otherwise: " + sa.getDescription() + ")", false);
    }

    // Whether to put a card on top of the library or the bottom (scry-like): hidden unknown cards are not asked.
    @Override
    public boolean willPutCardOnTop(final Card c) {
        final boolean r = super.willPutCardOnTop(c);
        return log.isEnabled() && !SyntheticCards.isUnknown(c)
                ? yesNo("top of library?", null, "Put " + log.describe(c) + " on top of the library? (no: on the bottom)", r) : r;
    }

    // Two-way choices of various kinds (heads or tails, tap or untap, odds or evens, ...).
    @Override
    public boolean chooseBinary(final SpellAbility sa, final String question, final BinaryChoiceType kindOfChoice, final Boolean defaultVal) {
        final boolean r = super.chooseBinary(sa, question, kindOfChoice, defaultVal);
        if (!log.isEnabled()) {
            return r;
        }
        final String[] names = binaryNames(kindOfChoice);
        final List<String> chosen = log.decide(player.getName(), "choose between two", source(sa), prompt(question, "Choose"),
                List.of(new DecisionLog.Option(names[0], names[0]), new DecisionLog.Option(names[1], names[1])), 1, 1, false,
                List.of(r ? names[0] : names[1]));
        return chosen.get(0).equals(names[0]);
    }

    /** The names of the two answers for a kind of binary choice (BinaryChoiceType is a Forge enum). */
    private static String[] binaryNames(final BinaryChoiceType t) {
        if (t == null) {
            return new String[] {"yes", "no"};
        }
        return switch (t.name()) {
            case "HeadsOrTails" -> new String[] {"heads", "tails"};
            case "TapOrUntap" -> new String[] {"tap", "untap"};
            case "OddsOrEvens" -> new String[] {"odds", "evens"};
            case "UntapOrLeaveTapped" -> new String[] {"untap", "leave tapped"};
            case "LeftOrRight" -> new String[] {"left", "right"};
            case "AddOrRemove" -> new String[] {"add", "remove"};
            case "IncreaseOrDecrease" -> new String[] {"increase", "decrease"};
            default -> new String[] {"first", "second"};
        };
    }

    // ---- numbers, colours, types, modes, counters ----------------------------------------------------

    // Choose a number between min and max (e.g. "choose a number"); the list is capped at 200 options so the question stays usable.
    @Override
    public int chooseNumber(final SpellAbility sa, final String title, final int min, final int max) {
        final int r = super.chooseNumber(sa, title, min, max);
        if (!log.isEnabled() || min >= max) {
            return r;
        }
        final List<DecisionLog.Option> opts = new ArrayList<>();
        for (int i = min; i <= Math.min(max, min + 200); i++) {
            opts.add(new DecisionLog.Option(Integer.toString(i), Integer.toString(i)));
        }
        return Integer.parseInt(log.decide(player.getName(), "choose a number", source(sa), prompt(title, "Choose a number"),
                opts, 1, 1, false, List.of(Integer.toString(r))).get(0));
    }

    // Choose a number from a given list (e.g. X from a list of values).
    @Override
    public int chooseNumber(final SpellAbility sa, final String title, final List<Integer> options, final Player relatedPlayer) {
        final var options0 = new ArrayList<>(list(options)); // the AI may change the list it is given
        final int r = super.chooseNumber(sa, title, options, relatedPlayer);
        if (!log.isEnabled() || options0.size() <= 1) {
            return r;
        }
        final List<DecisionLog.Option> opts = options0.stream().map(i -> new DecisionLog.Option(Integer.toString(i), Integer.toString(i))).toList();
        return Integer.parseInt(log.decide(player.getName(), "choose a number", source(sa), prompt(title, "Choose a number"),
                opts, 1, 1, false, List.of(Integer.toString(r))).get(0));
    }

    private static final byte[] COLORS = {MagicColor.WHITE, MagicColor.BLUE, MagicColor.BLACK, MagicColor.RED, MagicColor.GREEN};

    // Choose a colour ("choose a color", "name a color"), among the allowed ones.
    @Override
    public byte chooseColor(final String message, final SpellAbility sa, final ColorSet colors) {
        final byte r = super.chooseColor(message, sa, colors);
        if (!log.isEnabled() || colors.countColors() <= 1) {
            return r;
        }
        final List<DecisionLog.Option> opts = new ArrayList<>();
        for (final byte c : COLORS) {
            if (colors.hasAnyColor(c)) {
                final String n = MagicColor.toLongString(c);
                opts.add(new DecisionLog.Option(n, n));
            }
        }
        final String chosen = log.decide(player.getName(), "choose a color", source(sa), prompt(message, "Choose a color"),
                opts, 1, 1, false, List.of(MagicColor.toLongString(r))).get(0);
        return MagicColor.fromName(chosen);
    }

    // Choose a creature type, land type, basic land type, card type, ...
    @Override
    public String chooseSomeType(final String kindOfType, final SpellAbility sa, final Collection<String> validTypes, final boolean isOptional) {
        final var validTypes0 = new ArrayList<>(list(validTypes)); // the AI may change the list it is given
        final String r = super.chooseSomeType(kindOfType, sa, validTypes, isOptional);
        if (!log.isEnabled() || (validTypes0.size() <= 1 && !isOptional)) {
            return r;
        }
        final List<String> types = new ArrayList<>(validTypes0);
        final List<String> chosen = pick("choose a " + kindOfType.toLowerCase() + " type", sa, "Choose a " + kindOfType.toLowerCase() + " type",
                types, isOptional ? 0 : 1, 1, r == null ? List.of() : List.of(r));
        return chosen.isEmpty() ? null : chosen.get(0);
    }

    // Choose modes of a modal triggered ability or spell chosen on resolution (not when the scenario chose them as an action's "modes").
    @Override
    public List<AbilitySub> chooseModeForAbility(final SpellAbility sa, final List<AbilitySub> possible, final int min,
                                                 final int num, final boolean allowRepeat) {
        final var possible0 = new ArrayList<>(list(possible)); // the AI may change the list it is given
        final List<AbilitySub> r = super.chooseModeForAbility(sa, possible, min, num, allowRepeat);
        if (!log.isEnabled() || (possible0.size() <= num && min == num) || allowRepeat) {
            return r;
        }
        final List<DecisionLog.Option> opts = new ArrayList<>();
        for (int i = 0; i < possible0.size(); i++) {
            opts.add(new DecisionLog.Option(Integer.toString(i + 1), possible0.get(i).getDescription()));
        }
        final List<String> d = new ArrayList<>();
        if (r != null) {
            for (final AbilitySub m : r) {
                d.add(Integer.toString(possible0.indexOf(m) + 1));
            }
        }
        final List<String> chosen = log.decide(player.getName(), "choose modes", source(sa), "Choose " + (min == num ? num : min + " to " + num) + " modes",
                opts, min, num, false, d);
        final List<AbilitySub> out = new ArrayList<>();
        for (final String v : chosen) {
            out.add(possible0.get(Integer.parseInt(v) - 1));
        }
        return out;
    }

    // Choose which kind of counter to put or remove.
    @Override
    public CounterType chooseCounterType(final List<CounterType> options, final SpellAbility sa, final String prompt,
                                         final Map<String, Object> params) {
        final var options0 = new ArrayList<>(list(options)); // the AI may change the list it is given
        final CounterType r = super.chooseCounterType(options, sa, prompt, params);
        if (!log.isEnabled() || options0.size() <= 1) {
            return r;
        }
        final List<DecisionLog.Option> opts = options0.stream().map(c -> new DecisionLog.Option(c.getName(), c.getName())).toList();
        final String chosen = log.decide(player.getName(), "choose a counter type", source(sa), prompt(prompt, "Choose a counter type"),
                opts, 1, 1, false, r == null ? List.of() : List.of(r.getName())).get(0);
        return options0.stream().filter(c -> c.getName().equals(chosen)).findFirst().orElse(r);
    }

    /**
     * Two abilities with the same key do exactly the same thing, so their order cannot matter: same
     * source name, same text, same targets, and no reference to what triggered them (three Reckless
     * Fireweaver triggers, two storm copies of Grapeshot aimed at the same player).
     */
    static String sameEffectKey(final SpellAbility sa) {
        boolean usesTrigger = false;
        final StringBuilder targets = new StringBuilder();
        for (SpellAbility s = sa; s != null; s = s.getSubAbility()) {
            for (final String v : s.getMapParams().values()) {
                usesTrigger |= v != null && v.contains("Triggered");
            }
            if (s.usesTargeting()) {
                for (final forge.game.GameObject t : s.getTargets()) {
                    targets.append(t).append(',');
                }
            }
        }
        final String key = (sa.getHostCard() == null ? "" : sa.getHostCard().getName()) + "|" + sa.getDescription() + "|" + targets
                + (usesTrigger ? "|" + sa.getStackDescription() : "");
        return key.replaceAll(" ?\\(\\d+\\)", ""); // copies differ only by their card ids
    }

    // ---- ordering -------------------------------------------------------------------------------------

    // Triggers that go on the stack together are ordered by the player who controls them (rule 603.3b). Asked only when the order can matter.
    @Override
    public List<SpellAbility> orderSimultaneousSa(final List<SpellAbility> activePlayerSAs) {
        final var activePlayerSAs0 = new ArrayList<>(list(activePlayerSAs)); // the AI may change the list it is given
        final List<SpellAbility> r = super.orderSimultaneousSa(activePlayerSAs);
        // identical triggers of the same source (three Fireweaver triggers): their order changes nothing
        final long distinct = activePlayerSAs0.stream().map(RecordingController::sameEffectKey).distinct().count();
        if (!log.isEnabled() || distinct <= 1) {
            return r;
        }
        return order("order triggers", null,
                "Order your triggers: the first goes on the stack first, the last ends on top (resolves first)",
                activePlayerSAs0, r, x -> log.describe(x) + ": " + log.clean(x.getStackDescription()));
    }

    // When several cards go to a library or graveyard at once their order is chosen by their owner; asked only when the cards differ.
    @Override
    public CardCollectionView orderMoveToZoneList(final CardCollectionView cards, final ZoneType destinationZone, final SpellAbility source) {
        final var cards0 = new ArrayList<>(list(cards)); // the AI may change the list it is given
        final CardCollectionView r = super.orderMoveToZoneList(cards, destinationZone, source);
        final long distinct = cards0.stream().map(Card::getName).distinct().count();
        if (!log.isEnabled() || distinct <= 1 || !(destinationZone == ZoneType.Library || destinationZone == ZoneType.Graveyard)) {
            return r;
        }
        final String where = destinationZone == ZoneType.Library ? "library (the first ends on top)" : "graveyard";
        return new CardCollection(order("order cards0 going to the " + destinationZone.name().toLowerCase(), source,
                "Order the cards0 going to the " + where, list(cards0), list(r), log::describe));
    }

    // Several replacement effects apply to the same event: the affected player picks which goes first (rule 616.1).
    @Override
    public ReplacementEffect chooseSingleReplacementEffect(final List<ReplacementEffect> possibleReplacers) {
        final var possibleReplacers0 = new ArrayList<>(list(possibleReplacers)); // the AI may change the list it is given
        final ReplacementEffect r = super.chooseSingleReplacementEffect(possibleReplacers);
        if (!log.isEnabled() || possibleReplacers0.size() <= 1) {
            return r;
        }
        return pickOne("choose a replacement effect to apply first", null, "Which replacement effect applies first?",
                possibleReplacers0, r, x -> (x.getHostCard() == null ? "" : log.describe(x.getHostCard()) + ": ") + x.getDescription());
    }
}
