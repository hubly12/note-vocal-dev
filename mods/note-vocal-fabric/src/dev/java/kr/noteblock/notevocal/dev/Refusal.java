package kr.noteblock.notevocal.dev;

/** A release the loader will not use. {@link #stage} says which check failed (the stages run in this order); the message is shown to the player. */
public final class Refusal extends Exception {
    public enum Stage { SIGNATURE, PROOF, MANIFEST, MODULE, SCAN, START }

    private final Stage stage;

    public Refusal(Stage stage, String message) {
        super(message);
        this.stage = stage;
    }

    public Refusal(Stage stage, String message, Throwable cause) {
        super(message, cause);
        this.stage = stage;
    }

    public Stage stage() {
        return stage;
    }
}
