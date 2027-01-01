package app.nhipvi.api;

import java.security.SecureRandom;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static app.nhipvi.api.PlayPublisher.*;

class PlayTokenVaultTest {
    final UUID owner = UUID.randomUUID();
    final String token = UUID.randomUUID().toString();
    final String secret = newKey();
    final String subject = "test-member";
    final Instant until = Instant.now().plusSeconds(3600).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
    final PlayPublisher publisher = mock(PlayPublisher.class);
    JdbcClient db;
    TransactionTemplate tx;

    private static String newKey() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    @BeforeEach void setup() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:"+owner+";MODE=PostgreSQL;DB_CLOSE_DELAY=-1","sa","");
        db = JdbcClient.create(source);
        tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        db.sql("CREATE TABLE nv_account(id UUID PRIMARY KEY, google_subject varchar)").update();
        db.sql("INSERT INTO nv_account VALUES(?,?)").params(owner,subject).update();
        db.sql("CREATE TABLE nv_play_vault(id int primary key,key_check varchar)").update();
        db.sql("INSERT INTO nv_play_vault VALUES(1,null)").update();
        db.sql("""
            CREATE TABLE nv_play_purchase(purchase_id UUID DEFAULT random_uuid(),token varchar PRIMARY KEY,
              token_cipher varchar, account_id UUID, product varchar, valid_until timestamp with time zone,
              checked_at timestamp with time zone, acknowledged boolean, play_state varchar,
              play_expires_at timestamp with time zone,base_plan varchar,renewal varchar)
            """).update();
        db.sql("""
            INSERT INTO nv_play_purchase(token,account_id,product,valid_until,checked_at,acknowledged)
            VALUES (?,?,?,?,?,true)
            """).params(token,owner,SUB,until.atOffset(ZoneOffset.UTC),OffsetDateTime.now().minusHours(1)).update();
    }
    PlayTokenVault start(String value) { return new PlayTokenVault(db,tx,value,true); }
    String value(String column) { return db.sql("SELECT "+column+" FROM nv_play_purchase").query(String.class).single(); }

    @Test void migratesOnceAndPreservesHistoryLink() {
        assertFalse(start("").active());
        String link = value("purchase_id");
        var vault = start(secret);
        String lookup = value("token");
        String encrypted = value("token_cipher");
        assertTrue(lookup.matches("sha256:[0-9a-f]{64}"));
        assertFalse(encrypted.contains(token));
        assertEquals(token,start(secret).decrypt(owner,SUB,lookup,encrypted));
        assertEquals(encrypted,value("token_cipher"));
        assertEquals(link,value("purchase_id"));
        assertNotEquals(encrypted,vault.encrypt(owner,SUB,token));
        assertThrows(IllegalStateException.class,()->start(""));
        assertThrows(IllegalStateException.class,()->start(newKey()));
        assertThrows(IllegalStateException.class,()->start("bad"));
        assertThrows(IllegalStateException.class,()->vault.decrypt(UUID.randomUUID(),SUB,lookup,encrypted));
        assertThrows(IllegalStateException.class,()->vault.decrypt(owner,LIFE,lookup,encrypted));
        assertThrows(IllegalStateException.class,()->vault.decrypt(owner,SUB,lookup,encrypted.substring(0,encrypted.length()-4)));
    }

    @Test void failedMigrationRollsBackMarkerAndTokens() {
        db.sql("ALTER TABLE nv_play_purchase ADD CONSTRAINT unavailable CHECK (token_cipher IS NULL)").update();
        assertThrows(org.springframework.dao.DataAccessException.class,()->start(secret));
        assertEquals(token,value("token"));
        assertTrue(db.sql("SELECT token_cipher FROM nv_play_purchase").query(String.class).optional().isEmpty());
        assertTrue(db.sql("SELECT key_check FROM nv_play_vault").query(String.class).optional().isEmpty());
        db.sql("ALTER TABLE nv_play_purchase DROP CONSTRAINT unavailable").update();
        assertTrue(start(secret).active());
    }

    @Test void refreshRenewalRestoreAndRevocation() {
        var vault = start(secret);
        var billing = new PlayBilling(db,publisher,vault,true);
        String binding = billing.binding(subject);
        when(publisher.lookup(SUB,token,binding)).thenReturn(new Grant(until,true),
            new Grant(until.plusSeconds(3600),true),new Grant(Instant.EPOCH,true));
        assertEquals(until,billing.entitlement(owner,subject,Instant.EPOCH,true,null).until());
        billing.refreshPurchase(token);
        assertEquals(until.plusSeconds(3600),billing.entitlement(owner,subject,Instant.EPOCH,false,null).until());
        billing.refreshPurchase(token);
        assertEquals("expired",billing.entitlement(owner,subject,Instant.EPOCH,false,null).kind());
        String order = "t".repeat(2048);
        when(publisher.lookup(LIFE,order,binding)).thenReturn(new Grant(FOREVER,false),new Grant(FOREVER,true));
        billing.claim(owner,subject,new PlayBilling.Receipt(LIFE,order));
        verify(publisher).acknowledge(LIFE,order);
        billing.claim(owner,subject,new PlayBilling.Receipt(LIFE,order));
        assertEquals(2,db.sql("SELECT count(*) FROM nv_play_purchase").query(Integer.class).single());
        assertEquals(0,db.sql("SELECT count(*) FROM nv_play_purchase WHERE token_cipher IS NULL OR token NOT LIKE 'sha256:%'").query(Integer.class).single());
        assertEquals(FOREVER,billing.entitlement(owner,subject,Instant.EPOCH,true,null).until());
    }
}
