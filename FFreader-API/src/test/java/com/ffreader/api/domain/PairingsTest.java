package com.ffreader.api.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PairingsTest {

    @Test
    void readsEachBracketedGroupAsAPairing() {
        assertThat(Pairings.parse("[Harry P., Daphne G.] [Ron W., Luna L.] Sirius B."))
                .containsExactly("Harry P./Daphne G.", "Ron W./Luna L.");
    }

    @Test
    void storesPairingsInOneColumnAndReadsThemBack() {
        String stored = Pairings.encode("[Harry P., Daphne G.] [Ron W., Luna L.]");

        assertThat(stored).isEqualTo("Harry P./Daphne G.|Ron W./Luna L.");
        assertThat(Pairings.decode(stored)).containsExactly("Harry P./Daphne G.", "Ron W./Luna L.");
    }

    @Test
    void hasNoPairingWithoutBrackets() {
        assertThat(Pairings.encode("Harry P., Hermione G.")).isNull();
        assertThat(Pairings.encode(null)).isNull();
        assertThat(Pairings.decode(null)).isEmpty();
    }

    @Test
    void listsEveryCharacterOnce() {
        assertThat(Pairings.characters("[Harry P., Daphne G.] Sirius B., Harry P."))
                .containsExactly("Harry P.", "Daphne G.", "Sirius B.");
    }

    @Test
    void derivesPairingsWhenTheStoryIsSaved() {
        Fanfic fanfic = new Fanfic();
        fanfic.setCharacters("[A., B.] C.");

        fanfic.onCreate();

        assertThat(fanfic.getPairings()).isEqualTo("A./B.");
    }
}
