package net.idea.modbcum.c;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Enumeration;

import org.junit.Test;

/**
 * Guards the driver-registration fix: {@code getConnection} loads the driver
 * via {@code Class.forName} (idempotent) instead of registering a fresh
 * {@code new Driver()} instance with {@link DriverManager} on every call, which
 * accumulated driver instances forever.
 */
public class MySQLSingleConnectionTest {

    @Test
    public void repeatedConnectionsDoNotRegisterAdditionalDrivers() throws Exception {
        MySQLSingleConnection<Object> connections = new MySQLSingleConnection<Object>(null, "missing.properties");
        int before = mysqlDriverCount();

        expectNoSuitableDriver(connections);
        int afterFirstCall = mysqlDriverCount();
        expectNoSuitableDriver(connections);

        assertTrue(afterFirstCall >= before);
        assertEquals(afterFirstCall, mysqlDriverCount());
    }

    private static void expectNoSuitableDriver(MySQLSingleConnection<Object> connections) throws Exception {
        try {
            connections.getConnection("jdbc:not-mysql:test");
            fail("Expected an unsupported JDBC URL");
        } catch (SQLException expected) {
        }
    }

    private static int mysqlDriverCount() {
        int count = 0;
        Enumeration<Driver> drivers = DriverManager.getDrivers();
        while (drivers.hasMoreElements())
            if ("com.mysql.jdbc.Driver".equals(drivers.nextElement().getClass().getName()))
                count++;
        return count;
    }
}
