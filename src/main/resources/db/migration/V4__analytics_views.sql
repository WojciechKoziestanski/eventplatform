CREATE VIEW dwh.v_reservations_monthly AS
WITH m AS (
    SELECT d.year, d.month,
           to_char(make_date(d.year, d.month, 1), 'YYYY-MM')        AS period,
           count(*)                                                  AS reservations,
           count(*) FILTER (WHERE f.status = 'CANCELLED')            AS cancelled,
        sum(f.seats_count - f.cancelled_seats)                    AS seats,
           sum(f.paid_amount)                                        AS revenue,
           round(avg(f.reservation_amount) FILTER (WHERE f.status <> 'CANCELLED'), 2) AS avg_value
    FROM dwh.fact_reservation f
             JOIN dwh.dim_date d ON d.date_key = f.reservation_date_key
    GROUP BY d.year, d.month
)
SELECT m.*,
       round(100.0 * cancelled / reservations, 1)                    AS cancel_rate,
       lag(reservations) OVER w                                      AS prev_reservations,
    lag(revenue)      OVER w                                      AS prev_revenue,
    lag(cancelled)    OVER w                                      AS prev_cancelled,
    lag(avg_value)    OVER w                                      AS prev_avg_value,
    round(100.0 * (reservations - lag(reservations) OVER w) / NULLIF(lag(reservations) OVER w, 0), 1) AS reservations_change_pct,
       round(100.0 * (revenue - lag(revenue) OVER w) / NULLIF(lag(revenue) OVER w, 0), 1)                AS revenue_change_pct
FROM m
         WINDOW w AS (ORDER BY year, month);

CREATE VIEW dwh.v_category_summary AS
SELECT c.name                                                        AS category,
       count(*)                                                      AS reservations,
       count(*) FILTER (WHERE f.status = 'CANCELLED')                AS cancelled,
    sum(f.seats_count - f.cancelled_seats)                        AS seats,
       sum(f.paid_amount)                                            AS revenue,
       round(avg(f.reservation_amount) FILTER (WHERE f.status <> 'CANCELLED'), 2) AS avg_value,
       round(100.0 * sum(f.paid_amount) / sum(sum(f.paid_amount)) OVER (), 1)     AS revenue_share_pct
FROM dwh.fact_reservation f
         JOIN dwh.dim_category c ON c.category_key = f.category_key
GROUP BY c.name;

CREATE VIEW dwh.v_city_summary AS
SELECT l.city,
       count(DISTINCT f.event_key)                                   AS events,
       count(*)                                                      AS reservations,
       sum(f.seats_count - f.cancelled_seats)                        AS seats,
       sum(f.paid_amount)                                            AS revenue,
       round(100.0 * count(*) FILTER (WHERE f.status = 'CANCELLED') / count(*), 1) AS cancel_rate
FROM dwh.fact_reservation f
         JOIN dwh.dim_location l ON l.location_key = f.location_key
GROUP BY l.city;

CREATE VIEW dwh.v_event_summary AS
SELECT e.title, c.name AS category, l.city, o.name AS organizer,
       e.start_at::date                                              AS event_date,
    e.total_seats,
       sum(f.seats_count - f.cancelled_seats)                        AS seats,
       round(100.0 * sum(f.seats_count - f.cancelled_seats) / e.total_seats, 1) AS occupancy_pct,
       sum(f.paid_amount)                                            AS revenue
FROM dwh.fact_reservation f
         JOIN dwh.dim_event e     ON e.event_key = f.event_key
         JOIN dwh.dim_category c  ON c.category_key = f.category_key
         JOIN dwh.dim_location l  ON l.location_key = f.location_key
         JOIN dwh.dim_organizer o ON o.organizer_key = f.organizer_key
GROUP BY e.event_key, e.title, c.name, l.city, o.name, e.start_at, e.total_seats;

CREATE VIEW dwh.v_user_summary AS
SELECT cur.full_name, cur.city                                       AS current_city,
       count(*)                                                      AS reservations,
       count(*) FILTER (WHERE f.status = 'CANCELLED')                AS cancelled,
    sum(f.seats_count - f.cancelled_seats)                        AS seats,
       sum(f.paid_amount)                                            AS revenue
FROM dwh.fact_reservation f
         JOIN dwh.dim_user u   ON u.user_key = f.user_key
         JOIN dwh.dim_user cur ON cur.user_id = u.user_id AND cur.is_current
GROUP BY cur.user_id, cur.full_name, cur.city;

CREATE VIEW dwh.v_organizer_summary AS
SELECT o.name                                                        AS organizer,
       count(DISTINCT f.event_key)                                   AS events,
       count(*)                                                      AS reservations,
       sum(f.paid_amount)                                            AS revenue,
       round(sum(f.paid_amount) / count(DISTINCT f.event_key), 2)    AS revenue_per_event,
       round(100.0 * count(*) FILTER (WHERE f.status = 'CANCELLED') / count(*), 1) AS cancel_rate
FROM dwh.fact_reservation f
         JOIN dwh.dim_organizer o ON o.organizer_key = f.organizer_key
GROUP BY o.name;

CREATE VIEW dwh.v_revenue_detail AS
SELECT d.year, d.quarter, d.month, d.month_name,
       e.title                                                       AS event,
       f.paid_amount                                                 AS revenue,
       f.seats_count - f.cancelled_seats                             AS seats
FROM dwh.fact_reservation f
         JOIN dwh.dim_date d  ON d.date_key = f.event_date_key
         JOIN dwh.dim_event e ON e.event_key = f.event_key;