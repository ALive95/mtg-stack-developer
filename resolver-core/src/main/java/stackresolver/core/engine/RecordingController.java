package stackresolver.core.engine;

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
 * The AI controller, unchanged in what it decides, but every real choice it makes during
 * resolution is written to a {@link DecisionLog}. Phase 4 replaces the recording with questions.
 */
public class RecordingController extends PlayerControllerAi {

    private final DecisionLog log;

    public RecordingController(final Game game, final Player p, final LobbyPlayer lp, final DecisionLog log) {
        super(game, p, lp);
        this.log = log;
    }

    private void note(final String kind, final SpellAbility sa, final String prompt, final Object choice) {
        log.add(new DecisionLog.Decision(player.getName(), kind,
                sa == null || sa.getHostCard() == null ? null : log.describe(sa.getHostCard()),
                prompt == null || prompt.isBlank() ? null : prompt, log.describe(choice)));
    }

    @Override
    public CardCollectionView choosePermanentsToSacrifice(final SpellAbility sa, final int min, final int max,
                                                          final CardCollectionView validTargets, final String message) {
        final CardCollectionView r = super.choosePermanentsToSacrifice(sa, min, max, validTargets, message);
        if (validTargets.size() > min || min != max) {
            note("choose permanents to sacrifice", sa, message, r);
        }
        return r;
    }

    @Override
    public CardCollectionView choosePermanentsToDestroy(final SpellAbility sa, final int min, final int max,
                                                        final CardCollectionView validTargets, final String message) {
        final CardCollectionView r = super.choosePermanentsToDestroy(sa, min, max, validTargets, message);
        if (validTargets.size() > min || min != max) {
            note("choose permanents to destroy", sa, message, r);
        }
        return r;
    }

    @Override
    public CardCollectionView chooseCardsForEffect(final CardCollectionView sourceList, final SpellAbility sa, final String title,
                                                   final int min, final int max, final boolean isOptional, final Map<String, Object> params) {
        final CardCollectionView r = super.chooseCardsForEffect(sourceList, sa, title, min, max, isOptional, params);
        if (sourceList.size() > min || isOptional || min != max) {
            note("choose cards", sa, title, r);
        }
        return r;
    }

    @Override
    public <T extends GameEntity> T chooseSingleEntityForEffect(final FCollectionView<T> optionList, final DelayedReveal delayedReveal,
                                                                final SpellAbility sa, final String title, final boolean isOptional,
                                                                final Player targetedPlayer, final Map<String, Object> params) {
        final T r = super.chooseSingleEntityForEffect(optionList, delayedReveal, sa, title, isOptional, targetedPlayer, params);
        if (optionList.size() > 1 || isOptional) {
            note("choose one", sa, title, r);
        }
        return r;
    }

    @Override
    public <T extends GameEntity> List<T> chooseEntitiesForEffect(final FCollectionView<T> optionList, final int min, final int max,
                                                                  final DelayedReveal delayedReveal, final SpellAbility sa, final String title,
                                                                  final Player targetedPlayer, final Map<String, Object> params) {
        final List<T> r = super.chooseEntitiesForEffect(optionList, min, max, delayedReveal, sa, title, targetedPlayer, params);
        if (optionList.size() > min || min != max) {
            note("choose several", sa, title, r);
        }
        return r;
    }

    @Override
    public SpellAbility chooseSingleSpellForEffect(final List<SpellAbility> spells, final SpellAbility sa, final String title,
                                                   final Map<String, Object> params) {
        final SpellAbility r = super.chooseSingleSpellForEffect(spells, sa, title, params);
        if (spells.size() > 1) {
            note("choose a spell or ability", sa, title, r);
        }
        return r;
    }

    @Override
    public boolean confirmAction(final SpellAbility sa, final PlayerActionConfirmMode mode, final String message,
                                 final List<String> options, final Card cardToShow, final Map<String, Object> params) {
        final boolean r = super.confirmAction(sa, mode, message, options, cardToShow, params);
        note("yes or no", sa, message, r ? "yes" : "no");
        return r;
    }

    @Override
    public boolean confirmTrigger(final WrappedAbility wrapper) {
        final boolean r = super.confirmTrigger(wrapper);
        note("optional trigger", wrapper, wrapper.getStackDescription(), r ? "yes" : "no");
        return r;
    }

    @Override
    public boolean confirmReplacementEffect(final ReplacementEffect replacementEffect, final SpellAbility effectSA,
                                           final GameEntity affected, final String question) {
        final boolean r = super.confirmReplacementEffect(replacementEffect, effectSA, affected, question);
        note("optional replacement effect", effectSA, question, r ? "yes" : "no");
        return r;
    }

    @Override
    public CardCollectionView orderMoveToZoneList(final CardCollectionView cards, final ZoneType destinationZone, final SpellAbility source) {
        final CardCollectionView r = super.orderMoveToZoneList(cards, destinationZone, source);
        final long distinct = cards.stream().map(Card::getName).distinct().count();
        if (distinct > 1 && (destinationZone == ZoneType.Library || destinationZone == ZoneType.Graveyard)) {
            note("order cards going to the " + destinationZone.name().toLowerCase(), source, null, r);
        }
        return r;
    }

    @Override
    public CardCollection chooseCardsToDiscardFrom(final Player p, final SpellAbility sa, final CardCollection validCards,
                                                   final int min, final int max, final CardCollectionView visibleToChooser) {
        final CardCollection r = super.chooseCardsToDiscardFrom(p, sa, validCards, min, max, visibleToChooser);
        if (validCards.size() > min || min != max) {
            note("choose cards to discard", sa, null, r);
        }
        return r;
    }

    @Override
    public String chooseSomeType(final String kindOfType, final SpellAbility sa, final Collection<String> validTypes, final boolean isOptional) {
        final String r = super.chooseSomeType(kindOfType, sa, validTypes, isOptional);
        note("choose a " + kindOfType.toLowerCase() + " type", sa, null, r);
        return r;
    }

    @Override
    public int chooseNumber(final SpellAbility sa, final String title, final int min, final int max) {
        final int r = super.chooseNumber(sa, title, min, max);
        if (min != max) {
            note("choose a number", sa, title, r);
        }
        return r;
    }

    @Override
    public int chooseNumber(final SpellAbility sa, final String title, final List<Integer> options, final Player relatedPlayer) {
        final int r = super.chooseNumber(sa, title, options, relatedPlayer);
        if (options.size() > 1) {
            note("choose a number", sa, title, r);
        }
        return r;
    }

    @Override
    public boolean chooseBinary(final SpellAbility sa, final String question, final BinaryChoiceType kindOfChoice, final Boolean defaultVal) {
        final boolean r = super.chooseBinary(sa, question, kindOfChoice, defaultVal);
        note("choose between two options", sa, question, r ? "first" : "second");
        return r;
    }

    @Override
    public List<AbilitySub> chooseModeForAbility(final SpellAbility sa, final List<AbilitySub> possible, final int min,
                                                 final int num, final boolean allowRepeat) {
        final List<AbilitySub> r = super.chooseModeForAbility(sa, possible, min, num, allowRepeat);
        if (possible.size() > num || min != num) {
            note("choose modes", sa, null, r == null ? List.of() : r.stream().map(SpellAbility::getDescription).toList());
        }
        return r;
    }

    @Override
    public byte chooseColor(final String message, final SpellAbility sa, final ColorSet colors) {
        final byte r = super.chooseColor(message, sa, colors);
        if (colors.countColors() > 1) {
            note("choose a color", sa, message, MagicColor.toLongString(r));
        }
        return r;
    }

    @Override
    public ColorSet chooseColors(final String message, final SpellAbility sa, final int min, final int max, final ColorSet options) {
        final ColorSet r = super.chooseColors(message, sa, min, max, options);
        note("choose colors", sa, message, r.toString());
        return r;
    }

    @Override
    public CounterType chooseCounterType(final List<CounterType> options, final SpellAbility sa, final String prompt,
                                         final Map<String, Object> params) {
        final CounterType r = super.chooseCounterType(options, sa, prompt, params);
        if (options.size() > 1) {
            note("choose a counter type", sa, prompt, r == null ? null : r.getName());
        }
        return r;
    }

    @Override
    public ReplacementEffect chooseSingleReplacementEffect(final List<ReplacementEffect> possibleReplacers) {
        final ReplacementEffect r = super.chooseSingleReplacementEffect(possibleReplacers);
        if (possibleReplacers.size() > 1) {
            log.add(new DecisionLog.Decision(player.getName(), "order replacement effects",
                    r == null || r.getHostCard() == null ? null : log.describe(r.getHostCard()), null,
                    "applied first: " + (r == null ? "nothing" : r.getDescription())));
        }
        return r;
    }

    @Override
    public boolean payCostToPreventEffect(final Cost cost, final SpellAbility sa, final boolean alreadyPaid,
                                          final FCollectionView<Player> allPayers) {
        final boolean r = super.payCostToPreventEffect(cost, sa, alreadyPaid, allPayers);
        note("pay an optional cost (" + cost.toSimpleString() + ")", sa, null, r ? "pays" : "does not pay");
        return r;
    }

    @Override
    public List<SpellAbility> orderSimultaneousSa(final List<SpellAbility> activePlayerSAs) {
        final List<SpellAbility> r = super.orderSimultaneousSa(activePlayerSAs);
        // identical triggers of the same source (three Fireweaver triggers): their order changes nothing
        final long distinct = activePlayerSAs.stream()
                .map(sa -> (sa.getHostCard() == null ? "" : sa.getHostCard().getId()) + "|" + sa.getStackDescription()
                        + "|" + sa.getTargets())
                .distinct().count();
        if (distinct > 1) {
            log.add(new DecisionLog.Decision(player.getName(), "order simultaneous triggers", null, null,
                    "put on the stack in this order (last = top): "
                            + String.join(", ", r.stream().map(log::describe).toList())));
        }
        return r;
    }

    @Override
    public Card chooseSingleCardForZoneChange(final ZoneType destination, final List<ZoneType> origin, final SpellAbility sa,
                                              final CardCollection fetchList, final DelayedReveal delayedReveal,
                                              final String selectPrompt, final boolean isOptional, final Player decider) {
        final Card r = super.chooseSingleCardForZoneChange(destination, origin, sa, fetchList, delayedReveal, selectPrompt, isOptional, decider);
        if (fetchList.size() > 1 || isOptional) {
            note("choose a card to move", sa, selectPrompt, r);
        }
        return r;
    }

    @Override
    public boolean willPutCardOnTop(final Card c) {
        final boolean r = super.willPutCardOnTop(c);
        log.add(new DecisionLog.Decision(player.getName(), "top or bottom of library", log.describe(c), null, r ? "top" : "bottom"));
        return r;
    }
}
