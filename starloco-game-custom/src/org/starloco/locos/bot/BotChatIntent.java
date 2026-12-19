package org.starloco.locos.bot;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * Classe les messages des joueurs pour eviter que les bots repondent a tout :
 * - ACK : « ok », « merci », « lol », emoji seul... -> aucune reponse ;
 * - GREETING : « salut », « bonjour Toto », « hello tout le monde » -> reponse ;
 * - QUESTION : « ? » ou tournure interrogative -> reponse ;
 * - STATEMENT : phrase/confidence -> reponse seulement si le bot est nomme
 *   ou s'il y a une conversation active avec lui.
 */
public final class BotChatIntent {
    public enum Kind {
        ACK, GREETING, QUESTION, STATEMENT
    }

    private static final Set<String> ACK_WORDS = new HashSet<>(Arrays.asList(
            "ok", "oki", "okok", "okkk", "okkkk", "okay", "okey", "okidoki", "daccord", "dac", "dak", "dacc",
            "oui", "ouais", "ouai", "ouaip", "yep", "yes", "non", "nan", "nope", "bof", "mouais",
            "merci", "mercii", "mrc", "beaucoup", "thanks", "thx", "mdr", "mdrr", "mdrrr", "mdrrrr",
            "lol", "lool", "ptdr", "ptdrr", "lolilol", "xd", "xdd", "hihi", "hehe", "ahah",
            "ca", "va", "cv", "bien", "tres", "super", "cool", "top",
            "parfait", "nickel", "genial", "excellent", "bon", "bonne", "journee", "soiree",
            "nuit", "a", "plus", "bye", "revoir", "ciao", "ah", "ahah", "haha", "hum",
            "toi", "aussi", "de", "rien", "pas", "grave", "pardon", "desole", "dsl",
            "bravo", "gg", "wp", "bien", "joue", "bienvenue"
    ));

    private static final Set<String> GREETING_WORDS = new HashSet<>(Arrays.asList(
            "bonjour", "salut", "coucou", "hello", "bonsoir", "hey", "yo", "re", "plop",
            "cc", "wesh", "wsh", "hola", "hi", "slt", "bjr", "bsr", "plop"
    ));

    private static final Set<String> LAST_INTERROGATIVE = new HashSet<>(Arrays.asList(
            "quoi", "qui", "ou", "quand", "pourquoi", "comment", "combien",
            "quel", "quelle", "quels", "quelles"
    ));

    private static final String[] QUESTION_PHRASES = {
            "est ce que", "est-ce que", "qu est ce", "qu'est ce", "quest ce", "qu est-ce",
            "c est quoi", "c'est quoi", "cqoi", "quoi de neuf",
            "tu connais", "tu sais", "tu peux", "tu pourrais", "tu veux", "tu fais",
            "tu penses", "tu crois", "tu aimes", "tu joues", "tu viens", "tu vas",
            "tu comptes", "tu cherches", "tu parles", "tu me", "tu nous", "tu m",
            "tu vends", "tu achetes", "tu fais quoi", "tu as quoi", "tu es qui",
            "tu me conseilles", "tu me recommandes", "tu conseilles", "tu recommandes",
            "tu penses quoi", "tu en penses quoi", "t en penses quoi",
            "c est qui", "sert a quoi", "ca sert a quoi",
            "t es", "t'es", "t as", "t'as",
            "vous connaissez", "vous savez", "vous pouvez", "vous voulez", "vous faites",
            "vous venez", "vous allez", "vous cherchez", "vous parlez", "vous me", "vous nous",
            "sais tu", "sais-tu", "peux tu", "peux-tu", "connais tu", "connais-tu",
            "as tu", "as-tu", "penses tu", "penses-tu", "crois tu", "crois-tu",
            "est ce", "qu est", "qui est", "qui a", "qui va", "qui veut", "qui peut",
            "qui connait", "ou est", "ou sont", "ou se trouve", "ou aller", "ou va",
            "quand est", "quand va", "quand as", "comment", "pourquoi", "combien",
            "quel age", "quelle heure", "dis moi", "dis-moi", "dis moi", "raconte moi",
            "raconte-moi", "explique moi", "explique-moi", "montre moi", "montre-moi",
            "parle moi", "parle-moi", "y a t il", "y a-t-il", "il y a t il",
            "on peut", "je peux", "peut on", "peut-on", "je voudrais", "j aimerais",
            "j'aimerais", "je cherche", "ca va", "ca va bien", "comment ca va",
            "tu es la", "t es la", "quelqu un", "quelqu'un"
    };

    private static final Set<String> INTERROGATIVE_START = new HashSet<>(Arrays.asList(
            "qui", "que", "quoi", "ou", "quand", "pourquoi", "comment", "combien",
            "quel", "quelle", "quels", "quelles", "lequel", "laquelle", "est", "suis",
            "peux", "pourrais", "sais", "connais", "penses", "crois", "aimes", "joues",
            "viens", "veux", "vas", "comptes", "cherches", "dis", "raconte", "explique",
            "montre", "parle"
    ));

    private BotChatIntent() {
    }

    public static Kind classify(String message) {
        if (message == null) {
            return Kind.ACK;
        }
        String norm = BotKnowledge.normalize(message).trim();
        String words = norm.replaceAll("[^a-z0-9]+", " ").trim();
        if (words.isEmpty()) {
            return Kind.ACK;
        }
        String padded = " " + words + " ";
        String[] tokens = words.split(" ");

        if (norm.contains("?") || containsQuestionPhrase(padded)) {
            return Kind.QUESTION;
        }
        if (tokens.length > 1 && INTERROGATIVE_START.contains(tokens[0])) {
            return Kind.QUESTION;
        }
        if (tokens.length >= 2 && LAST_INTERROGATIVE.contains(tokens[tokens.length - 1])) {
            return Kind.QUESTION;
        }
        if (tokens.length <= 6 && allTokensKnown(tokens, ACK_WORDS)) {
            return Kind.ACK;
        }
        if (tokens.length <= 4 && GREETING_WORDS.contains(tokens[0])) {
            return Kind.GREETING;
        }
        return Kind.STATEMENT;
    }

    private static boolean containsQuestionPhrase(String padded) {
        for (String phrase : QUESTION_PHRASES) {
            if (padded.contains(" " + phrase + " ")) {
                return true;
            }
        }
        return false;
    }

    private static boolean allTokensKnown(String[] tokens, Set<String> known) {
        for (String token : tokens) {
            if (!known.contains(token)) {
                return false;
            }
        }
        return true;
    }
}
