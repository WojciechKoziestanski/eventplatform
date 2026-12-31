package io.github.wojciechkoziestanski.eventplatform.analytics;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api")
public class AnalyticsController {

    private final JdbcTemplate jdbc;

    public AnalyticsController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/kpi")
    public Map<String, Object> kpi() {
        return jdbc.queryForMap("""
                SELECT count(*) AS reservations,
                       sum(paid_amount) AS revenue,
                       round(avg(reservation_amount) FILTER (WHERE status <> 'CANCELLED'), 2) AS avg_value,
                       count(*) FILTER (WHERE status = 'CANCELLED') AS cancelled,
                       round(100.0 * count(*) FILTER (WHERE status = 'CANCELLED') / count(*), 1) AS cancel_rate
                FROM dwh.fact_reservation""");
    }

    @GetMapping("/monthly")
    public List<Map<String, Object>> monthly() {
        return jdbc.queryForList("""
                SELECT period, reservations, cancelled, revenue, cancel_rate
                FROM dwh.v_reservations_monthly ORDER BY year, month""");
    }

    @GetMapping("/comparison")
    public Map<String, Object> comparison() {
        return jdbc.queryForMap("""
                SELECT period, reservations, prev_reservations, reservations_change_pct,
                       revenue, prev_revenue, revenue_change_pct,
                       cancelled, prev_cancelled, avg_value, prev_avg_value
                FROM dwh.v_reservations_monthly ORDER BY year DESC, month DESC LIMIT 1""");
    }

    @GetMapping("/categories")
    public List<Map<String, Object>> categories() {
        return jdbc.queryForList("SELECT * FROM dwh.v_category_summary ORDER BY revenue DESC");
    }

    @GetMapping("/cities")
    public List<Map<String, Object>> cities() {
        return jdbc.queryForList("SELECT * FROM dwh.v_city_summary ORDER BY revenue DESC");
    }

    @GetMapping("/top-events")
    public List<Map<String, Object>> topEvents() {
        return jdbc.queryForList("SELECT * FROM dwh.v_event_summary ORDER BY seats DESC LIMIT 10");
    }

    @GetMapping("/top-users")
    public List<Map<String, Object>> topUsers() {
        return jdbc.queryForList("SELECT * FROM dwh.v_user_summary ORDER BY reservations DESC LIMIT 10");
    }

    @GetMapping("/organizers")
    public List<Map<String, Object>> organizers() {
        return jdbc.queryForList("SELECT * FROM dwh.v_organizer_summary ORDER BY revenue DESC LIMIT 10");
    }

    @GetMapping("/drilldown")
    public List<Map<String, Object>> drilldown(@RequestParam(required = false) Integer year,
                                               @RequestParam(required = false) Integer quarter,
                                               @RequestParam(required = false) Integer month) {
        if (year == null) {
            return jdbc.queryForList("""
                    SELECT year AS key, year::text AS label, sum(revenue) AS revenue
                    FROM dwh.v_revenue_detail GROUP BY year ORDER BY year""");
        }
        if (quarter == null) {
            return jdbc.queryForList("""
                    SELECT quarter AS key, 'Q' || quarter AS label, sum(revenue) AS revenue
                    FROM dwh.v_revenue_detail WHERE year = ? GROUP BY quarter ORDER BY quarter""", year);
        }
        if (month == null) {
            return jdbc.queryForList("""
                    SELECT month AS key, month_name AS label, sum(revenue) AS revenue
                    FROM dwh.v_revenue_detail WHERE year = ? AND quarter = ?
                    GROUP BY month, month_name ORDER BY month""", year, quarter);
        }
        return jdbc.queryForList("""
                SELECT event AS key, event AS label, sum(revenue) AS revenue
                FROM dwh.v_revenue_detail WHERE year = ? AND month = ?
                GROUP BY event ORDER BY revenue DESC LIMIT 15""", year, month);
    }
}