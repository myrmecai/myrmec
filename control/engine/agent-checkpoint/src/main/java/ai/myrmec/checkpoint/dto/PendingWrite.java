// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 The Myrmec Authors
package ai.myrmec.checkpoint.dto; import com.fasterxml.jackson.annotation.JsonCreator; import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonPropertyOrder; import com.fasterxml.jackson.annotation.JsonValue; import java.util.List;
import java.util.Objects; @JsonFormat(shape = JsonFormat.Shape.ARRAY)
@JsonPropertyOrder({"taskId", "channel", "type", "valueBase64", "idx"}) public final class PendingWrite {     private final String taskId;
    private final String channel;     private final String type;     private final String valueBase64;     private final Integer idx;
    public PendingWrite(String taskId, String channel, String type, String valueBase64, Integer idx) {
        this.taskId = Objects.requireNonNull(taskId, "taskId");         this.channel = Objects.requireNonNull(channel, "channel");
        this.type = Objects.requireNonNull(type, "type");         this.valueBase64 = Objects.requireNonNull(valueBase64, "valueBase64");
        this.idx = Objects.requireNonNull(idx, "idx");     }     @JsonCreator(mode = JsonCreator.Mode.DELEGATING)
    public static PendingWrite fromArray(List<Object> values) {         if (values == null || values.size() != 5) {
            throw new IllegalArgumentException("pending write must be a five-element array");         }
        for (int index = 0; index < 4; index += 1) {             if (!(values.get(index) instanceof String)) {
                throw new IllegalArgumentException("pending write field " + index + " must be a string");             }         }
        if (!(values.get(4) instanceof Number number)                 || number.intValue() != number.doubleValue()) {
            throw new IllegalArgumentException("pending write idx must be an integer");         }         return new PendingWrite(
                (String) values.get(0),                 (String) values.get(1),                 (String) values.get(2),
                (String) values.get(3),                 number.intValue());     }     @JsonValue     public List<Object> toArray() {
        return List.of(taskId, channel, type, valueBase64, idx);     }     public String taskId() { return taskId; }
    public String channel() { return channel; }     public String type() { return type; }
    public String valueBase64() { return valueBase64; }     public Integer idx() { return idx; } }
