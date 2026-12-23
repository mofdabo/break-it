package me.mdabo.breakit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class DatabaseAddressTest {

    @Test
    void readsAnAddressTheWayNeonWritesIt() {
        var address = DatabaseConfig.Address.parse(
                "postgresql://mo:p%40ss+1@ep-x.aws.neon.tech/shop?sslmode=require&channel_binding=require");

        assertThat(address.jdbcUrl()).isEqualTo(
                "jdbc:postgresql://ep-x.aws.neon.tech/shop?sslmode=require&channelBinding=require");
        assertThat(address.user()).isEqualTo("mo");
        assertThat(address.password()).isEqualTo("p@ss+1");
    }
}
