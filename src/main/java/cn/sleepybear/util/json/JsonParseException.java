package cn.sleepybear.util.json;

import java.io.Serial;

/**
 * JSON 解析失败时抛出的异常。
 */
public final class JsonParseException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 4564396048780147939L;

    /**
     * 发生解析错误时的字符位置。
     */
    public final int position;

    /**
     * 创建 JSON 解析异常。
     *
     * @param message  错误消息
     * @param position 失败位置
     */
    public JsonParseException(String message, int position) {
        super(message + " (at " + position + ")");
        this.position = position;
    }
}
