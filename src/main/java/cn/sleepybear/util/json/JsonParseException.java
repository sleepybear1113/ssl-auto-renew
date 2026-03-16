package cn.sleepybear.util.json;

/**
 * Thrown when JSON parsing fails.
 */
public final class JsonParseException extends RuntimeException {
    public final int position;

    public JsonParseException(String message, int position) {
        super(message + " (at " + position + ")");
        this.position = position;
    }
}
