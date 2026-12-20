import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Local SQL benchmark helper used by scripts/benchmarks.py.
 *
 * Seeds deterministic synthetic visit rows into the same schema as the app
 * (H2 in-memory by default, or the running MySQL instance with --full) and
 * measures detail aggregation vs pre-aggregated daily-table queries. Only
 * synthetic 2000-01-01..07 rows are written and they are removed afterwards.
 */
public final class BenchmarkSql {
    private static final String[] DAYS = {
        "2000-01-01", "2000-01-02", "2000-01-03", "2000-01-04",
        "2000-01-05", "2000-01-06", "2000-01-07"
    };

    private BenchmarkSql() {}

    private interface TimedQuery {
        void run() throws SQLException;
    }

    public static void main(String[] args) throws Exception {
        Map<String, String> opts = parseArgs(args);
        String url = opts.getOrDefault("url", "");
        String user = opts.getOrDefault("user", "");
        String password = opts.getOrDefault("password", "");
        int rows = Integer.parseInt(opts.getOrDefault("rows", "50000"));
        int iterations = Integer.parseInt(opts.getOrDefault("iterations", "15"));
        int warmup = Integer.parseInt(opts.getOrDefault("warmup", "3"));
        if (rows < 1 || iterations < 1 || warmup < 0) {
            throw new IllegalArgumentException("rows/iterations must be positive and warmup >= 0");
        }
        boolean h2 = url.startsWith("jdbc:h2:");
        if (h2) {
            Class.forName("org.h2.Driver");
        } else if (url.startsWith("jdbc:mysql:")) {
            Class.forName("com.mysql.cj.jdbc.Driver");
        } else {
            throw new IllegalArgumentException("Unsupported JDBC URL");
        }

        try (Connection conn = DriverManager.getConnection(url, user, password)) {
            conn.setAutoCommit(false);
            try {
                if (h2) {
                    String schemaPath = opts.get("schema");
                    if (schemaPath == null || schemaPath.isBlank()) {
                        throw new IllegalArgumentException("--schema is required for H2");
                    }
                    executeSchema(conn, Path.of(schemaPath));
                    conn.commit();
                }
                cleanup(conn);
                conn.commit();

                seed(conn, rows);
                DatasetSummary dataset = aggregateDaily(conn, rows);
                conn.commit();

                String day = DAYS[DAYS.length - 1];
                String firstDay = DAYS[0];

                // 每次计时都新建 PreparedStatement 并执行，贴近应用每次请求新建 JDBC 查询的行为，
                // 避免 H2 复用同一语句/参数时的结果缓存导致虚高。
                String detailDaySql =
                        "SELECT COUNT(*), COUNT(DISTINCT visitor), COUNT(DISTINCT member_id) "
                                + "FROM visit WHERE day_key = ?";
                TimedQuery detailDayQuery = () -> {
                    try (PreparedStatement ps = conn.prepareStatement(detailDaySql)) {
                        ps.setString(1, day);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) throw new IllegalStateException("missing detail day row");
                            consume(rs.getLong(1), rs.getLong(2), rs.getLong(3));
                        }
                    }
                };

                String dailyDaySql = "SELECT pv,uv,dau FROM daily WHERE day_key = ?";
                TimedQuery dailyDayQuery = () -> {
                    try (PreparedStatement ps = conn.prepareStatement(dailyDaySql)) {
                        ps.setString(1, day);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) throw new IllegalStateException("missing daily day row");
                            consume(rs.getLong(1), rs.getLong(2), rs.getLong(3));
                        }
                    }
                };

                String detailWeekSql =
                        "SELECT day_key, COUNT(*), COUNT(DISTINCT visitor), COUNT(DISTINCT member_id) "
                                + "FROM visit WHERE day_key >= ? GROUP BY day_key ORDER BY day_key DESC";
                TimedQuery detailWeekQuery = () -> {
                    try (PreparedStatement ps = conn.prepareStatement(detailWeekSql)) {
                        ps.setString(1, firstDay);
                        try (ResultSet rs = ps.executeQuery()) {
                            int seen = 0;
                            while (rs.next()) {
                                consume(rs.getLong(2), rs.getLong(3), rs.getLong(4));
                                seen++;
                            }
                            if (seen == 0) throw new IllegalStateException("missing detail week rows");
                        }
                    }
                };

                String dailyWeekSql = "SELECT day_key,pv,uv,dau FROM daily ORDER BY day_key DESC LIMIT 7";
                TimedQuery dailyWeekQuery = () -> {
                    try (PreparedStatement ps = conn.prepareStatement(dailyWeekSql);
                         ResultSet rs = ps.executeQuery()) {
                        int seen = 0;
                        while (rs.next()) {
                            consume(rs.getLong(2), rs.getLong(3), rs.getLong(4));
                            seen++;
                        }
                        if (seen == 0) throw new IllegalStateException("missing daily week rows");
                    }
                };

                double[] detailDaySamples = measure(detailDayQuery, warmup, iterations);
                double[] dailyDaySamples = measure(dailyDayQuery, warmup, iterations);
                double[] detailWeekSamples = measure(detailWeekQuery, warmup, iterations);
                double[] dailyWeekSamples = measure(dailyWeekQuery, warmup, iterations);

                String engine = conn.getMetaData().getDatabaseProductName() + " "
                        + conn.getMetaData().getDatabaseProductVersion();
                System.out.println(
                        toJson(engine, dataset, detailDaySamples, dailyDaySamples,
                                detailWeekSamples, dailyWeekSamples));
            } finally {
                try {
                    conn.rollback();
                } catch (SQLException ignored) {
                    // best effort cleanup
                }
                try {
                    cleanup(conn);
                    conn.commit();
                } catch (SQLException ignored) {
                    // best effort cleanup
                }
            }
        }
    }

    private static void consume(long a, long b, long c) {
        if (a < 0 || b < 0 || c < 0) {
            throw new IllegalStateException("negative aggregate result");
        }
    }

    private static Map<String, String> parseArgs(String[] args) {
        Map<String, String> opts = new HashMap<>();
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (!arg.startsWith("--")) continue;
            String key = arg.substring(2);
            String value = i + 1 < args.length && !args[i + 1].startsWith("--")
                    ? args[++i]
                    : "";
            opts.put(key, value);
        }
        return opts;
    }

    private static void executeSchema(Connection conn, Path schemaPath) throws Exception {
        String sql = Files.readString(schemaPath, StandardCharsets.UTF_8);
        try (Statement statement = conn.createStatement()) {
            for (String part : sql.split(";")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) {
                    statement.execute(trimmed);
                }
            }
        }
    }

    private static void cleanup(Connection conn) throws SQLException {
        try (PreparedStatement visit = conn.prepareStatement(
                     "DELETE FROM visit WHERE day_key IN (?,?,?,?,?,?,?)");
             PreparedStatement daily = conn.prepareStatement(
                     "DELETE FROM daily WHERE day_key IN (?,?,?,?,?,?,?)")) {
            for (int i = 0; i < DAYS.length; i++) {
                visit.setString(i + 1, DAYS[i]);
                daily.setString(i + 1, DAYS[i]);
            }
            visit.executeUpdate();
            daily.executeUpdate();
        }
    }

    private static int visitorsFor(int rows) {
        return Math.max(1, Math.min(2000, rows / 10));
    }

    private static int membersFor(int visitors) {
        return Math.max(1, Math.min(visitors, visitors / 2));
    }

    private static void seed(Connection conn, int rows) throws SQLException {
        int visitors = visitorsFor(rows);
        int members = membersFor(visitors);
        String sql = "INSERT INTO visit(event_id,visitor,member_id,day_key,page) VALUES(?,?,?,?,?)";
        try (PreparedStatement insert = conn.prepareStatement(sql)) {
            for (int i = 0; i < rows; i++) {
                insert.setString(1, String.format(Locale.ROOT, "bench-e-%010d", i));
                insert.setString(2, String.format(Locale.ROOT, "bench-v-%06d", i % visitors));
                if (i % 5 == 0) {
                    insert.setNull(3, java.sql.Types.VARCHAR);
                } else {
                    insert.setString(3, String.format(Locale.ROOT, "bench-m-%06d", i % members));
                }
                insert.setString(4, DAYS[i % DAYS.length]);
                insert.setString(5, "bench");
                insert.addBatch();
                if ((i + 1) % 1000 == 0) {
                    insert.executeBatch();
                }
            }
            insert.executeBatch();
        }
        conn.commit();
    }

    private static final class DatasetSummary {
        int rows;
        int days;
        int visitors;
        int members;
        long pvDay;
        long uvDay;
        long dauDay;
        long pvWeek;
        long uvWeek;
        long dauWeek;
    }

    private static DatasetSummary aggregateDaily(Connection conn, int rows) throws SQLException {
        DatasetSummary summary = new DatasetSummary();
        summary.rows = rows;
        summary.days = DAYS.length;
        summary.visitors = visitorsFor(rows);
        summary.members = membersFor(summary.visitors);

        String groupSql = "SELECT day_key, COUNT(*), COUNT(DISTINCT visitor), COUNT(DISTINCT member_id) "
                + "FROM visit WHERE day_key >= ? AND day_key <= ? GROUP BY day_key ORDER BY day_key";
        try (PreparedStatement group = conn.prepareStatement(groupSql);
             PreparedStatement insert = conn.prepareStatement(
                     "INSERT INTO daily(day_key,pv,uv,dau) VALUES(?,?,?,?)")) {
            group.setString(1, DAYS[0]);
            group.setString(2, DAYS[DAYS.length - 1]);
            try (ResultSet rs = group.executeQuery()) {
                while (rs.next()) {
                    String day = rs.getString(1);
                    long pv = rs.getLong(2);
                    long uv = rs.getLong(3);
                    long dau = rs.getLong(4);
                    insert.setString(1, day);
                    insert.setLong(2, pv);
                    insert.setLong(3, uv);
                    insert.setLong(4, dau);
                    insert.addBatch();
                    summary.pvWeek += pv;
                    if (day.equals(DAYS[DAYS.length - 1])) {
                        summary.pvDay = pv;
                        summary.uvDay = uv;
                        summary.dauDay = dau;
                    }
                }
            }
            insert.executeBatch();
        }
        String weekSql = "SELECT COUNT(*), COUNT(DISTINCT visitor), COUNT(DISTINCT member_id) "
                + "FROM visit WHERE day_key >= ? AND day_key <= ?";
        try (PreparedStatement week = conn.prepareStatement(weekSql)) {
            week.setString(1, DAYS[0]);
            week.setString(2, DAYS[DAYS.length - 1]);
            try (ResultSet rs = week.executeQuery()) {
                if (rs.next()) {
                    summary.pvWeek = rs.getLong(1);
                    summary.uvWeek = rs.getLong(2);
                    summary.dauWeek = rs.getLong(3);
                }
            }
        }
        return summary;
    }

    private static double[] measure(TimedQuery query, int warmup, int iterations)
            throws SQLException {
        for (int i = 0; i < warmup; i++) {
            query.run();
        }
        double[] samples = new double[iterations];
        for (int i = 0; i < iterations; i++) {
            long start = System.nanoTime();
            query.run();
            long end = System.nanoTime();
            samples[i] = Math.max(0.0, (end - start) / 1_000_000.0);
        }
        return samples;
    }

    private static String escape(String value) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }

    private static String samplesJson(double[] samples) {
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < samples.length; i++) {
            if (i > 0) out.append(',');
            out.append(String.format(Locale.ROOT, "%.4f", samples[i]));
        }
        return out.append(']').toString();
    }

    private static String toJson(
            String engine,
            DatasetSummary d,
            double[] detailDay,
            double[] dailyDay,
            double[] detailWeek,
            double[] dailyWeek) {
        return "{"
                + "\"engine\":\"" + escape(engine) + "\","
                + "\"dataset\":{"
                + "\"rows\":" + d.rows + ","
                + "\"days\":" + d.days + ","
                + "\"visitors\":" + d.visitors + ","
                + "\"members\":" + d.members + ","
                + "\"pv_day\":" + d.pvDay + ","
                + "\"uv_day\":" + d.uvDay + ","
                + "\"dau_day\":" + d.dauDay + ","
                + "\"pv_week\":" + d.pvWeek + ","
                + "\"uv_week\":" + d.uvWeek + ","
                + "\"dau_week\":" + d.dauWeek
                + "},"
                + "\"samples\":{"
                + "\"detail_day_ms\":" + samplesJson(detailDay) + ","
                + "\"daily_day_ms\":" + samplesJson(dailyDay) + ","
                + "\"detail_week_ms\":" + samplesJson(detailWeek) + ","
                + "\"daily_week_ms\":" + samplesJson(dailyWeek)
                + "}"
                + "}";
    }
}
