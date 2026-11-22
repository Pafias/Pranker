package me.pafias.pranker.pranks.modules.horror;

/**
 * A kind of horror sound. Voice chat plays the matching files from resources/horror/effect
 * (by file name without the trailing number), the vanilla backend uses a similar vanilla sound.
 */
public enum Cue {

    /** Someone far away screaming "help me", "save me", "it hurts" */
    CRIES("helpme", "saveme", "hurts"),
    LAUGH("laugh", "laughlong"),
    CHAINS("chains"),
    /** Incomprehensible muttering */
    CREEPY("creepy"),
    PIANO("piano"),
    STATIC("static"),
    SCREAM("scream");

    private final String[] groups;

    Cue(String... groups) {
        this.groups = groups;
    }

    public String[] getGroups() {
        return groups;
    }

}
