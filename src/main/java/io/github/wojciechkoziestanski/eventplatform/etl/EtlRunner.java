package io.github.wojciechkoziestanski.eventplatform.etl;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

@Component
@Order(2)
public class EtlRunner implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(EtlRunner.class);

    private static final String CLEAN_CITY = """
            COALESCE((SELECT mc.city FROM dwh.map_city mc WHERE mc.raw = lower(trim(%s))),
                     NULLIF(trim(%s), ''), 'Nieznane')""";

    private static final String CANONICAL_USERS = """
            SELECT DISTINCT ON (lower(trim(u.email)))
                   u.id, lower(trim(u.email)) AS email,
                   u.first_name || ' ' || u.last_name AS full_name,
                   %s AS city, u.registered_at
            FROM public.users u
            ORDER BY lower(trim(u.email)), u.id""".formatted(CLEAN_CITY.formatted("u.city", "u.city"));

    private final JdbcTemplate jdbc;

    public EtlRunner(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void run(String... args) {
        log.info("ETL: start");
        logDataQualityIssues();
        loadCategories();
        loadOrganizers();
        loadLocations();
        loadEvents();
        loadUsersScd2();
        loadFacts();
        printSummary();
        log.info("ETL: koniec");
    }


    private void logDataQualityIssues() {
        jdbc.update("""
                INSERT INTO dwh.etl_error (source_table, source_id, error_type, details)
                SELECT 'users', u.id, 'DUPLICATE_USER', 'scalony z użytkownikiem ' || c.id
                FROM public.users u
                JOIN (%s) c ON c.email = lower(trim(u.email))
                WHERE u.id <> c.id
                ON CONFLICT DO NOTHING""".formatted(CANONICAL_USERS));

        jdbc.update("""
                INSERT INTO dwh.etl_error (source_table, source_id, error_type, details)
                SELECT 'users', id, 'MISSING_CITY', 'miasto ustawione na Nieznane'
                FROM public.users WHERE city IS NULL OR trim(city) = ''
                ON CONFLICT DO NOTHING""");
        jdbc.update("""
                INSERT INTO dwh.etl_error (source_table, source_id, error_type, details)
                SELECT 'events', id, 'MISSING_CATEGORY', 'kategoria ustawiona na Nieznana'
                FROM public.events WHERE category_id IS NULL
                ON CONFLICT DO NOTHING""");

        jdbc.update("""
                INSERT INTO dwh.etl_error (source_table, source_id, error_type, details)
                SELECT 'reservations', r.id,
                       CASE WHEN ms.status IS NULL THEN 'INVALID_STATUS' ELSE 'STATUS_CORRECTED' END,
                       '''' || r.status || ''' -> ' || COALESCE(ms.status, 'odrzucona')
                FROM public.reservations r
                LEFT JOIN dwh.map_status ms ON ms.domain = 'reservation' AND ms.raw = upper(trim(r.status))
                WHERE ms.status IS NULL OR ms.status <> r.status
                ON CONFLICT DO NOTHING""");
        jdbc.update("""
                INSERT INTO dwh.etl_error (source_table, source_id, error_type, details)
                SELECT 'payments', p.id,
                       CASE WHEN ms.status IS NULL THEN 'INVALID_STATUS' ELSE 'STATUS_CORRECTED' END,
                       '''' || p.status || ''' -> ' || COALESCE(ms.status, 'pominięta')
                FROM public.payments p
                LEFT JOIN dwh.map_status ms ON ms.domain = 'payment' AND ms.raw = upper(trim(p.status))
                WHERE ms.status IS NULL OR ms.status <> p.status
                ON CONFLICT DO NOTHING""");

        jdbc.update("""
                INSERT INTO dwh.etl_error (source_table, source_id, error_type, details)
                SELECT 'reservations', id, 'INVALID_SEATS', 'liczba miejsc = ' || seats_count || ', rekord odrzucony'
                FROM public.reservations WHERE seats_count <= 0
                ON CONFLICT DO NOTHING""");

        jdbc.update("""
                INSERT INTO dwh.etl_error (source_table, source_id, error_type, details)
                SELECT 'payments', p.id, 'AMOUNT_TOO_HIGH',
                       'kwota ' || p.amount || ' > wartość rezerwacji ' || r.total_amount || ', przycięta'
                FROM public.payments p JOIN public.reservations r ON r.id = p.reservation_id
                WHERE p.amount > r.total_amount
                ON CONFLICT DO NOTHING""");
    }


    private void loadCategories() {
        jdbc.update("""
                INSERT INTO dwh.dim_category (category_id, name)
                SELECT id, name FROM public.categories
                ON CONFLICT (category_id) DO UPDATE SET name = EXCLUDED.name""");
    }

    private void loadOrganizers() {
        jdbc.update("""
                INSERT INTO dwh.dim_organizer (organizer_id, name, email)
                SELECT id, trim(name), lower(trim(email)) FROM public.organizers
                ON CONFLICT (organizer_id) DO UPDATE SET name = EXCLUDED.name, email = EXCLUDED.email""");
    }

    private void loadLocations() {
        jdbc.update("""
                INSERT INTO dwh.dim_location (location_id, name, city, postal_code, capacity, latitude, longitude)
                SELECT l.id, l.name, %s, l.postal_code, l.capacity, l.latitude, l.longitude
                FROM public.locations l
                ON CONFLICT (location_id) DO UPDATE SET
                    name = EXCLUDED.name, city = EXCLUDED.city, postal_code = EXCLUDED.postal_code,
                    capacity = EXCLUDED.capacity, latitude = EXCLUDED.latitude, longitude = EXCLUDED.longitude"""
                .formatted(CLEAN_CITY.formatted("l.city", "l.city")));
    }

    private void loadEvents() {
        jdbc.update("""
                INSERT INTO dwh.dim_event (event_id, title, start_at, end_at, status, ticket_price, total_seats)
                SELECT id, title, start_at, end_at, upper(trim(status)), ticket_price, total_seats
                FROM public.events
                ON CONFLICT (event_id) DO UPDATE SET
                    title = EXCLUDED.title, start_at = EXCLUDED.start_at, end_at = EXCLUDED.end_at,
                    status = EXCLUDED.status, ticket_price = EXCLUDED.ticket_price, total_seats = EXCLUDED.total_seats""");
    }


    private void loadUsersScd2() {
        int closed = jdbc.update("""
                UPDATE dwh.dim_user d SET valid_to = now(), is_current = FALSE
                FROM (%s) src
                WHERE d.user_id = src.id AND d.is_current AND d.city <> src.city""".formatted(CANONICAL_USERS));

        int inserted = jdbc.update("""
                INSERT INTO dwh.dim_user (user_id, email, full_name, city, valid_from, valid_to, is_current)
                SELECT src.id, src.email, src.full_name, src.city,
                       CASE WHEN EXISTS (SELECT 1 FROM dwh.dim_user x WHERE x.user_id = src.id)
                            THEN now() ELSE src.registered_at END,
                       NULL, TRUE
                FROM (%s) src
                WHERE NOT EXISTS (SELECT 1 FROM dwh.dim_user d WHERE d.user_id = src.id AND d.is_current)"""
                .formatted(CANONICAL_USERS));

        jdbc.update("""
                UPDATE dwh.dim_user d SET email = src.email, full_name = src.full_name
                FROM (%s) src
                WHERE d.user_id = src.id AND d.is_current
                  AND (d.email <> src.email OR d.full_name <> src.full_name)""".formatted(CANONICAL_USERS));

        log.info("  dim_user: zamknięte wersje {}, nowe wersje {}", closed, inserted);
    }


    private void loadFacts() {
        int loaded = jdbc.update("""
                WITH canon AS (
                    SELECT id, min(id) OVER (PARTITION BY lower(trim(email))) AS canonical_id
                    FROM public.users
                ),
                paid AS (
                    SELECT p.reservation_id, sum(LEAST(p.amount, r.total_amount)) AS amount
                    FROM public.payments p
                    JOIN public.reservations r ON r.id = p.reservation_id
                    JOIN dwh.map_status ms ON ms.domain = 'payment' AND ms.raw = upper(trim(p.status))
                    WHERE ms.status = 'PAID'
                    GROUP BY p.reservation_id
                )
                INSERT INTO dwh.fact_reservation (
                    reservation_id, reservation_date_key, event_date_key, user_key, event_key,
                    category_key, organizer_key, location_key, status,
                    seats_count, reservation_amount, paid_amount, cancelled_seats, loaded_at)
                SELECT r.id,
                       to_char(r.reserved_at, 'YYYYMMDD')::INT,
                       to_char(e.start_at, 'YYYYMMDD')::INT,
                       du.user_key,
                       de.event_key,
                       COALESCE(dc.category_key, -1),
                       dorg.organizer_key,
                       dl.location_key,
                       ms.status,
                       r.seats_count,
                       r.total_amount,
                       COALESCE(paid.amount, 0),
                       CASE WHEN ms.status = 'CANCELLED' THEN r.seats_count ELSE 0 END,
                       now()
                FROM public.reservations r
                JOIN dwh.map_status ms   ON ms.domain = 'reservation' AND ms.raw = upper(trim(r.status))
                JOIN public.events e     ON e.id = r.event_id
                JOIN dwh.dim_event de    ON de.event_id = e.id
                LEFT JOIN dwh.dim_category dc ON dc.category_id = e.category_id
                JOIN dwh.dim_organizer dorg   ON dorg.organizer_id = e.organizer_id
                JOIN dwh.dim_location dl      ON dl.location_id = e.location_id
                JOIN canon c             ON c.id = r.user_id
                -- wersja użytkownika ważna w chwili rezerwacji (SCD typ 2)
                JOIN LATERAL (
                    SELECT d.user_key FROM dwh.dim_user d
                    WHERE d.user_id = c.canonical_id
                    ORDER BY CASE WHEN d.valid_from <= r.reserved_at THEN d.valid_from END DESC NULLS LAST,
                             d.valid_from
                    LIMIT 1
                ) du ON TRUE
                LEFT JOIN paid ON paid.reservation_id = r.id
                WHERE r.seats_count > 0
                ON CONFLICT (reservation_id) DO UPDATE SET
                    reservation_date_key = EXCLUDED.reservation_date_key,
                    event_date_key       = EXCLUDED.event_date_key,
                    user_key             = EXCLUDED.user_key,
                    event_key            = EXCLUDED.event_key,
                    category_key         = EXCLUDED.category_key,
                    organizer_key        = EXCLUDED.organizer_key,
                    location_key         = EXCLUDED.location_key,
                    status               = EXCLUDED.status,
                    seats_count          = EXCLUDED.seats_count,
                    reservation_amount   = EXCLUDED.reservation_amount,
                    paid_amount          = EXCLUDED.paid_amount,
                    cancelled_seats      = EXCLUDED.cancelled_seats,
                    loaded_at            = EXCLUDED.loaded_at""");
        log.info("  fact_reservation: załadowano/zaktualizowano {} wierszy", loaded);
    }

    private void printSummary() {
        for (String table : List.of("dim_category", "dim_organizer", "dim_location",
                "dim_event", "dim_user", "fact_reservation")) {
            Integer count = jdbc.queryForObject("SELECT count(*) FROM dwh." + table, Integer.class);
            log.info("  dwh.{}: {} wierszy", table, count);
        }
        List<Map<String, Object>> errors = jdbc.queryForList("""
                SELECT error_type, count(*) AS cnt FROM dwh.etl_error
                GROUP BY error_type ORDER BY error_type""");
        for (Map<String, Object> e : errors) {
            log.info("  etl_error {}: {}", e.get("error_type"), e.get("cnt"));
        }
    }
}