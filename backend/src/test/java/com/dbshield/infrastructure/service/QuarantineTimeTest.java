package com.dbshield.infrastructure.service;
import com.dbshield.domain.model.ClientDatabase;
import com.dbshield.infrastructure.adapter.out.jdbc.*;
import org.junit.jupiter.api.Test;
import java.sql.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
public class QuarantineTimeTest {
    @Test void quarantineActuallyUpdatesOnlyTheSelectedRow() throws Exception {
        String url="jdbc:h2:mem:quarantine;DB_CLOSE_DELAY=-1";
        try(var setup=DriverManager.getConnection(url);var st=setup.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS records(id VARCHAR(20) PRIMARY KEY, quarantined BOOLEAN)");
            st.execute("DELETE FROM records");st.execute("INSERT INTO records VALUES ('one',FALSE),('two',FALSE)");
        }
        var connector=mock(SelectedDatabaseConnection.class);
        when(connector.open(any())).thenAnswer(x->DriverManager.getConnection(url));
        var adapter=new DynamicJdbcAdapter(connector);
        long start=System.nanoTime();
        adapter.quarantineRecord(ClientDatabase.builder().build(),"records","id","quarantined","one");
        assertTrue((System.nanoTime()-start)/1e9<2,"Local H2 update exceeded 2s; this is not a production SLA");
        try(var c=DriverManager.getConnection(url);var rs=c.createStatement().executeQuery("SELECT COUNT(*) FROM records WHERE quarantined=TRUE")) {
            assertTrue(rs.next());assertEquals(1,rs.getInt(1));
        }
        assertThrows(IllegalArgumentException.class,()->adapter.quarantineRecord(ClientDatabase.builder().build(),"records; DROP TABLE records","id","quarantined","one"));
    }
}
