package de.fittrack.repository;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import de.fittrack.db.Database;
import de.fittrack.domain.Dates;
import de.fittrack.lib.Crypto;
import de.fittrack.lib.Json;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** Connect: Einladungslinks, Verbindungen (Freunde) mit Freigaben und gemeinsame Trainings. */
public final class ConnectRepository {

    private static final String JOINT_CTX = "joint_sessions";

    private ConnectRepository() {
    }

    // ------------------------------------------------------------------ Einladungen

    /** Neuer Einladungscode; ein älterer Code desselben Nutzers wird ungültig. */
    public static void setInvite(long userId, String codeHash, String expiresAt) {
        Database.transaction(() -> {
            Database.update("DELETE FROM connect_invites WHERE user_id = ?", userId);
            Database.update("INSERT INTO connect_invites (code_hash, user_id, expires_at) VALUES (?, ?, ?)", codeHash, userId, expiresAt);
        });
    }

    /** Ablaufzeit der aktiven Einladung (oder null). */
    public static String activeInvite(long userId) {
        return Database.queryOne("SELECT expires_at FROM connect_invites WHERE user_id = ? AND expires_at > ?", rs -> rs.getString(1), userId, Dates.nowIso());
    }

    public static Long inviter(String codeHash) {
        return Database.queryOne("SELECT user_id FROM connect_invites WHERE code_hash = ? AND expires_at > ?", rs -> rs.getLong(1), codeHash, Dates.nowIso());
    }

    public static void deleteInvite(long userId) {
        Database.update("DELETE FROM connect_invites WHERE user_id = ?", userId);
    }

    // ------------------------------------------------------------------ Verbindungen

    /** Eine Verbindung aus Sicht von „me“: Freund, was ich teile, was er/sie teilt. */
    public record Friendship(long id, long me, long friend, List<String> iShare, List<String> theyShare, String since) {
    }

    private static List<String> list(String json) {
        List<String> out = new ArrayList<>();
        try {
            for (JsonNode n : Json.parse(json)) out.add(n.asText());
        } catch (IllegalArgumentException ignored) {
            // leer
        }
        return out;
    }

    private static Friendship map(ResultSet rs, long me) throws SQLException {
        long a = rs.getLong("user_a");
        boolean iAmA = a == me;
        return new Friendship(rs.getLong("id"), me, iAmA ? rs.getLong("user_b") : a,
                list(rs.getString(iAmA ? "share_a" : "share_b")), list(rs.getString(iAmA ? "share_b" : "share_a")), rs.getString("created_at"));
    }

    public static List<Friendship> friends(long me) {
        return Database.query("SELECT * FROM friendships WHERE user_a = ? OR user_b = ? ORDER BY created_at, id", rs -> map(rs, me), me, me);
    }

    /** Verbindung über ihre ID – nur wenn „me“ dazugehört. */
    public static Friendship friendship(long me, long id) {
        return Database.queryOne("SELECT * FROM friendships WHERE id = ? AND (user_a = ? OR user_b = ?)", rs -> map(rs, me), id, me, me);
    }

    /** Verbindung zwischen zwei Nutzern (oder null). */
    public static Friendship between(long me, long other) {
        return Database.queryOne("SELECT * FROM friendships WHERE user_a = ? AND user_b = ?", rs -> map(rs, me), Math.min(me, other), Math.max(me, other));
    }

    public static long connect(long u1, long u2, List<String> share1, List<String> share2) {
        boolean firstIsA = u1 < u2;
        return Database.insert("INSERT INTO friendships (user_a, user_b, share_a, share_b) VALUES (?, ?, ?, ?)",
                Math.min(u1, u2), Math.max(u1, u2), Json.stringify(Json.arr(firstIsA ? share1 : share2)), Json.stringify(Json.arr(firstIsA ? share2 : share1)));
    }

    /** Ändert, was „me“ in dieser Verbindung teilt. */
    public static boolean setShare(long me, long id, List<String> share) {
        String json = Json.stringify(Json.arr(share));
        return Database.update("UPDATE friendships SET share_a = CASE WHEN user_a = ? THEN ? ELSE share_a END, "
                + "share_b = CASE WHEN user_b = ? THEN ? ELSE share_b END WHERE id = ? AND (user_a = ? OR user_b = ?)",
                me, json, me, json, id, me, me) > 0;
    }

    public static boolean disconnect(long me, long id) {
        return Database.update("DELETE FROM friendships WHERE id = ? AND (user_a = ? OR user_b = ?)", id, me, me) > 0;
    }

    // ------------------------------------------------------------------ Gemeinsame Trainings

    /** { ...data, id, creatorId, partnerId, date, status, creatorSessionId, partnerSessionId, createdAt } */
    private static ObjectNode mapJoint(ResultSet rs) throws SQLException {
        ObjectNode j = (ObjectNode) Crypto.unseal(JOINT_CTX, rs.getLong("creator_id"), rs.getString("data_enc"));
        j.put("id", rs.getLong("id"));
        j.put("creatorId", rs.getLong("creator_id"));
        j.put("partnerId", rs.getLong("partner_id"));
        j.put("date", rs.getString("date"));
        j.put("status", rs.getString("status"));
        j.set("creatorSessionId", Json.node(Database.getLongOrNull(rs, "creator_session_id")));
        j.set("partnerSessionId", Json.node(Database.getLongOrNull(rs, "partner_session_id")));
        j.put("createdAt", rs.getString("created_at"));
        return j;
    }

    public static long addJoint(long creatorId, long partnerId, String date, ObjectNode data) {
        return Database.insert("INSERT INTO joint_sessions (creator_id, partner_id, date, data_enc) VALUES (?, ?, ?, ?)",
                creatorId, partnerId, date, Crypto.seal(JOINT_CTX, creatorId, data));
    }

    /** Gemeinsames Training, an dem „me“ beteiligt ist (oder null). */
    public static ObjectNode joint(long me, long id) {
        return Database.queryOne("SELECT * FROM joint_sessions WHERE id = ? AND (creator_id = ? OR partner_id = ?)", ConnectRepository::mapJoint, id, me, me);
    }

    /** Alle gemeinsamen Trainings ab einem Datum (alle Zustände). */
    public static List<ObjectNode> joints(long me, String fromDate) {
        return Database.query("SELECT * FROM joint_sessions WHERE (creator_id = ? OR partner_id = ?) AND date >= ? ORDER BY date, id",
                ConnectRepository::mapJoint, me, me, fromDate);
    }

    public static void setJointStatus(long id, String status, Long creatorSessionId, Long partnerSessionId) {
        Database.update("UPDATE joint_sessions SET status = ?, creator_session_id = COALESCE(?, creator_session_id), "
                + "partner_session_id = COALESCE(?, partner_session_id), updated_at = ? WHERE id = ?",
                status, creatorSessionId, partnerSessionId, Dates.nowIso(), id);
    }

    /** Offene Einladungen zwischen zwei Nutzern (beim Trennen der Verbindung). */
    public static int cancelPendingBetween(long u1, long u2) {
        return Database.update("UPDATE joint_sessions SET status = 'cancelled', updated_at = ? WHERE status = 'pending' AND "
                + "((creator_id = ? AND partner_id = ?) OR (creator_id = ? AND partner_id = ?))", Dates.nowIso(), u1, u2, u2, u1);
    }
}
