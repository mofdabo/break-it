package me.mdabo.breakit;

import com.zaxxer.hikari.HikariDataSource;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Connects to the database that Neon describes in DATABASE_URL (postgresql://user:password@host/name). */
@Configuration
@ConditionalOnExpression("'${DATABASE_URL_UNPOOLED:}${DATABASE_URL:}' != ''")
class DatabaseConfig {

    record Address(String jdbcUrl, String user, String password) {

        static Address parse(String url) {
            var uri = URI.create(url);
            var login = uri.getRawUserInfo() == null ? new String[0] : uri.getRawUserInfo().split(":", 2);
            var jdbcUrl = "jdbc:postgresql://" + uri.getHost() + (uri.getPort() > 0 ? ":" + uri.getPort() : "")
                    + uri.getRawPath() + (uri.getQuery() == null ? "" : "?" + channelBinding(uri.getRawQuery()));
            return new Address(jdbcUrl, login.length > 0 ? decode(login[0]) : null,
                    login.length > 1 ? decode(login[1]) : null);
        }

        // Neon writes this option the way psql spells it; the Java driver spells it differently.
        private static String channelBinding(String query) {
            return query.replace("channel_binding=", "channelBinding=");
        }

        private static String decode(String part) {
            return URLDecoder.decode(part.replace("+", "%2B"), StandardCharsets.UTF_8);
        }
    }

    @Bean
    HikariDataSource dataSource(Environment env) {
        // Prefer the direct address: Neon's pooled one can't hold the lock that migrations need.
        var direct = env.getProperty("DATABASE_URL_UNPOOLED", "");
        var address = Address.parse(direct.isBlank() ? env.getRequiredProperty("DATABASE_URL") : direct);
        var pool = new HikariDataSource();
        pool.setJdbcUrl(address.jdbcUrl());
        pool.setUsername(address.user());
        pool.setPassword(address.password());
        pool.setMaximumPoolSize(8);
        // Hold nothing open while idle, so the database can sleep too.
        pool.setMinimumIdle(0);
        pool.setIdleTimeout(30_000);
        return pool;
    }
}
