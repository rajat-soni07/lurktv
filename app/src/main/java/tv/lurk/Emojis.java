package tv.lurk;

import androidx.emoji2.text.EmojiCompat;

/** Runs text through EmojiCompat once its font has loaded; plain text until then. */
final class Emojis {
    private Emojis() {}

    static CharSequence of(CharSequence text) {
        if (text == null || text.length() == 0) return text;
        try {
            EmojiCompat ec = EmojiCompat.get();
            if (ec.getLoadState() != EmojiCompat.LOAD_STATE_SUCCEEDED) return text;
            return ec.process(text, 0, text.length(), Integer.MAX_VALUE, EmojiCompat.REPLACE_STRATEGY_NON_EXISTENT);
        } catch (IllegalStateException e) {
            return text;
        }
    }
}
