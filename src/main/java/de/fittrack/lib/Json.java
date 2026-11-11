package de.fittrack.lib;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.DoubleNode;
import com.fasterxml.jackson.databind.node.IntNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.LongNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.NumericNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.ValueNode;
import com.fasterxml.jackson.databind.ser.std.StdSerializer;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Collection;
import java.util.Map;

/**
 * JSON-Hilfen mit demselben Zahlenformat wie JavaScript.
 *
 * JavaScript kennt nur einen Zahlentyp: JSON.stringify(5.0) ergibt "5", nicht "5.0".
 * Damit die Antworten byte-gleich zum Node-Original bleiben (und das Frontend unverändert
 * funktioniert), werden ganzzahlige Kommazahlen hier immer als Ganzzahl abgelegt und geschrieben.
 * Objekte behalten die Reihenfolge ihrer Felder (wie JavaScript-Objekte).
 */
public final class Json {

    public static final ObjectMapper MAPPER = createMapper();

    private Json() {
    }

    private static ObjectMapper createMapper() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.setNodeFactory(new JsNodeFactory());
        SimpleModule numbers = new SimpleModule("js-numbers");
        numbers.addSerializer(Double.class, new JsDoubleSerializer());
        numbers.addSerializer(double.class, new JsDoubleSerializer());
        mapper.registerModule(numbers);
        mapper.configure(DeserializationFeature.FAIL_ON_TRAILING_TOKENS, true);
        return mapper;
    }

    // ------------------------------------------------------------------ Erzeugen

    public static ObjectNode obj() {
        return MAPPER.createObjectNode();
    }

    /** Objekt aus Schlüssel-Wert-Paaren: obj("a", 1, "b", "x"). Werte werden mit {@link #node(Object)} umgewandelt. */
    public static ObjectNode obj(Object... keyValues) {
        if (keyValues.length % 2 != 0) throw new IllegalArgumentException("Json.obj: ungerade Anzahl an Argumenten (Schlüssel ohne Wert?)");
        ObjectNode o = obj();
        for (int i = 0; i < keyValues.length; i += 2) {
            // Die Liste ist bewusst untypisiert (kurz wie ein JS-Objektliteral); vertauschte Argumente fallen hier sofort auf
            if (!(keyValues[i] instanceof String key)) {
                throw new IllegalArgumentException("Json.obj: Argument " + i + " muss ein Schlüssel (Text) sein, ist aber " + keyValues[i]);
            }
            o.set(key, node(keyValues[i + 1]));
        }
        return o;
    }

    public static ArrayNode arr() {
        return MAPPER.createArrayNode();
    }

    public static ArrayNode arr(Collection<?> items) {
        ArrayNode a = arr();
        for (Object item : items) a.add(node(item));
        return a;
    }

    public static ArrayNode arrOf(Object... items) {
        ArrayNode a = arr();
        for (Object item : items) a.add(node(item));
        return a;
    }

    /**
     * Wandelt einen Java-Wert in einen JSON-Knoten um (null → null, Zahl, Text, Liste, Map, Knoten).
     * NaN und ±Infinity werden wie bei JSON.stringify zu null (Jackson schriebe sonst den Text "NaN").
     */
    public static JsonNode node(Object value) {
        JsonNodeFactory f = MAPPER.getNodeFactory();
        if (value == null) return NullNode.getInstance();
        if (value instanceof JsonNode n) return n;
        if (value instanceof String s) return f.textNode(s);
        if (value instanceof Boolean b) return f.booleanNode(b);
        if (value instanceof Integer i) return f.numberNode(i);
        if (value instanceof Long l) return f.numberNode(l);
        if (value instanceof Double d) return Double.isFinite(d) ? f.numberNode(d) : NullNode.getInstance();
        if (value instanceof Float fl) return Float.isFinite(fl) ? f.numberNode(fl.doubleValue()) : NullNode.getInstance();
        if (value instanceof Number n) return f.numberNode(n.doubleValue());
        if (value instanceof Collection<?> c) return arr(c);
        if (value instanceof Map<?, ?> m) {
            ObjectNode o = obj();
            m.forEach((k, v) -> o.set(String.valueOf(k), node(v)));
            return o;
        }
        return MAPPER.valueToTree(value);
    }

    /** Zahl im JavaScript-Format (ganzzahlige Werte als Ganzzahl). */
    public static NumericNode num(double value) {
        return JsNodeFactory.jsNumber(value);
    }

    // ------------------------------------------------------------------ Lesen / Schreiben

    public static JsonNode parse(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Ungültiges JSON", e);
        }
    }

    public static JsonNode parse(byte[] bytes) throws IOException {
        return MAPPER.readTree(bytes);
    }

    public static JsonNode parse(InputStream in) {
        try {
            return MAPPER.readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static String stringify(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ Lesehilfen (wie optional chaining in JS)

    public static boolean isEmpty(JsonNode v) {
        return v == null || v.isMissingNode() || v.isNull();
    }

    /** Text oder null. */
    public static String str(JsonNode parent, String field) {
        JsonNode v = parent == null ? null : parent.get(field);
        return isEmpty(v) ? null : v.asText();
    }

    /** Zahl oder null (nur echte Zahlen, wie Number.isFinite in JS). */
    public static Double dbl(JsonNode parent, String field) {
        JsonNode v = parent == null ? null : parent.get(field);
        return v != null && v.isNumber() ? v.doubleValue() : null;
    }

    public static double dbl(JsonNode parent, String field, double fallback) {
        Double d = dbl(parent, field);
        return d == null ? fallback : d;
    }

    /** JavaScript-Wahrheitswert eines Feldes (fehlend, null, false, 0, "" → false). */
    public static boolean truthy(JsonNode v) {
        if (isEmpty(v)) return false;
        if (v.isBoolean()) return v.booleanValue();
        if (v.isNumber()) return v.doubleValue() != 0 && !Double.isNaN(v.doubleValue());
        if (v.isTextual()) return !v.textValue().isEmpty();
        return true;
    }

    /** Ein Objekt-Feld als ObjectNode oder null. */
    public static ObjectNode objOrNull(JsonNode parent, String field) {
        JsonNode v = parent == null ? null : parent.get(field);
        return v instanceof ObjectNode o ? o : null;
    }

    /** Ein Feld als Liste (fehlt es, eine leere Liste). */
    public static ArrayNode arrOrEmpty(JsonNode parent, String field) {
        JsonNode v = parent == null ? null : parent.get(field);
        return v instanceof ArrayNode a ? a : arr();
    }

    // ------------------------------------------------------------------ Zahlenformat wie JavaScript

    /**
     * NaN oder ±Infinity: rechnet wie eine Zahl (z. B. fehlende Körpergröße im BMI), wird aber wie bei
     * JSON.stringify als null geschrieben. Ohne diese Klasse schriebe Jackson den Text "NaN" (Verbesserung 31).
     */
    static final class NonFiniteNode extends NumericNode {
        private static final long serialVersionUID = 1L;
        private final double value;

        NonFiniteNode(double value) {
            this.value = value;
        }

        @Override
        public void serialize(JsonGenerator g, SerializerProvider provider) throws IOException {
            g.writeNull();
        }

        @Override
        public com.fasterxml.jackson.core.JsonToken asToken() {
            return com.fasterxml.jackson.core.JsonToken.VALUE_NUMBER_FLOAT;
        }

        @Override
        public com.fasterxml.jackson.core.JsonParser.NumberType numberType() {
            return com.fasterxml.jackson.core.JsonParser.NumberType.DOUBLE;
        }

        @Override
        public boolean isFloatingPointNumber() {
            return true;
        }

        @Override
        public boolean isDouble() {
            return true;
        }

        @Override
        public Number numberValue() {
            return value;
        }

        @Override
        public int intValue() {
            return (int) value;
        }

        @Override
        public long longValue() {
            return (long) value;
        }

        @Override
        public double doubleValue() {
            return value;
        }

        @Override
        public java.math.BigDecimal decimalValue() {
            return java.math.BigDecimal.ZERO;
        }

        @Override
        public java.math.BigInteger bigIntegerValue() {
            return java.math.BigInteger.ZERO;
        }

        @Override
        public boolean canConvertToInt() {
            return false;
        }

        @Override
        public boolean canConvertToLong() {
            return false;
        }

        @Override
        public boolean isNaN() {
            return true;
        }

        @Override
        public String asText() {
            return "null";
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof NonFiniteNode n && Double.compare(n.value, value) == 0;
        }

        @Override
        public int hashCode() {
            return Double.hashCode(value);
        }
    }

    /** Legt ganzzahlige Kommazahlen als Ganzzahl ab: 5.0 → 5, −0.0 → 0. */
    static final class JsNodeFactory extends JsonNodeFactory {
        private static final long serialVersionUID = 1L;

        JsNodeFactory() {
            super(false);
        }

        static NumericNode jsNumber(double v) {
            if (!Double.isFinite(v)) return new NonFiniteNode(v);
            if (v == Math.rint(v) && Math.abs(v) < 9.007199254740992E15) {
                long l = (long) v;
                if (l >= Integer.MIN_VALUE && l <= Integer.MAX_VALUE) return IntNode.valueOf((int) l);
                return LongNode.valueOf(l);
            }
            return DoubleNode.valueOf(v);
        }

        @Override
        public NumericNode numberNode(double v) {
            return jsNumber(v);
        }

        @Override
        public ValueNode numberNode(Double value) {
            return value == null ? nullNode() : jsNumber(value);
        }

        /** Ganzzahlen im int-Bereich immer als IntNode (JavaScript kennt keinen Unterschied). */
        @Override
        public NumericNode numberNode(long v) {
            if (v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE) return IntNode.valueOf((int) v);
            return LongNode.valueOf(v);
        }

        @Override
        public ValueNode numberNode(Long value) {
            return value == null ? nullNode() : numberNode(value.longValue());
        }

        @Override
        public NumericNode numberNode(float v) {
            return jsNumber(v);
        }

        @Override
        public ValueNode numberNode(Float value) {
            return value == null ? nullNode() : jsNumber(value);
        }
    }

    /** Für Java-Objekte (Records), die direkt serialisiert werden. */
    static final class JsDoubleSerializer extends StdSerializer<Double> {
        private static final long serialVersionUID = 1L;

        JsDoubleSerializer() {
            super(Double.class);
        }

        @Override
        public void serialize(Double value, JsonGenerator gen, SerializerProvider provider) throws IOException {
            double v = value;
            if (!Double.isFinite(v)) gen.writeNull();
            else if (v == Math.rint(v) && Math.abs(v) < 9.007199254740992E15) gen.writeNumber((long) v);
            else gen.writeNumber(v);
        }
    }
}
