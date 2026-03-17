package cn.sleepybear.util.json;

import java.io.Serial;

/**
 * Thrown when JSON parsing fails.
 */
public final class JsonParseException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 4564396048780147939L;

    public final int position;

    public JsonParseException(String message, int position) {
        super(message + " (at " + position + ")");
        this.position = position;
    }
}
