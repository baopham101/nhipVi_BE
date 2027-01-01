package app.nhipvi.api;

import java.time.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;
import static app.nhipvi.api.PlayPublisher.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:billing;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa", "spring.datasource.password=",
    "nhipvi.google-audience=test.apps.googleusercontent.com", "PLAY_BILLING_ENABLED=true",
    "PLAY_PUSH_AUDIENCE=https://example.org/v1/play/rtdn",
    "PLAY_PUSH_EMAIL=push@test.iam.gserviceaccount.com"
})
class PlayBillingTest {
    @Autowired AccountController api;
    @Autowired PlayTokenVault vault;
    @Autowired JdbcClient db;
    @Autowired ObjectMapper json;
    @MockitoBean PlayPublisher play;

    private Jwt user(String id) {
        return Jwt.withTokenValue("test").header("alg","none").subject(id).build();
    }

    @Autowired PlayNotifications notifications;
    @Autowired org.springframework.web.context.WebApplicationContext context;

    @Test void pushRequiresAuthentication() throws Exception {
        var client = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(context)
            .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity()).build();
        client.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(PlayNotifications.PATH))
            .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isUnauthorized());
    }
    private void push(String key,String token) {
        String data = """
            {"packageName":"com.nhipvi.app","%s":{"purchaseToken":"%s"}}
            """.formatted(key,token);
        notifications.receive(json.createObjectNode().set("message",json.createObjectNode().put("data",
            java.util.Base64.getEncoder().encodeToString(data.getBytes(java.nio.charset.StandardCharsets.UTF_8)))));
    }

    @Test void notificationsRefreshKnownPurchasesOnly() {
        push("testNotification","ignored");
        push("subscriptionNotification","unknown");
        verifyNoInteractions(play);
        assertThrows(ResponseStatusException.class,()->notifications.receive(json.createObjectNode()));
        var member = user("push");
        var owner = api.register(member);
        var expiry = Instant.now().plusSeconds(3600).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        when(play.lookup(SUB,"order",owner.billingId())).thenReturn(
            new Grant(expiry,true),new Grant(expiry.plusSeconds(3600),true),new Grant(Instant.EPOCH,true));
        api.claim(member,new PlayBilling.Receipt(SUB,"order"));
        push("subscriptionNotification","order");
        assertEquals(expiry.plusSeconds(3600),api.current(member).premiumUntil());
        push("voidedPurchaseNotification","order");
        push("subscriptionNotification","order");
        assertEquals("free",api.current(member).plan());
        when(play.lookup(LIFE,"life-order",owner.billingId())).thenReturn(
            new Grant(FOREVER,true),new Grant(Instant.EPOCH,true));
        api.claim(member,new PlayBilling.Receipt(LIFE,"life-order"));
        push("oneTimeProductNotification","life-order");
        assertEquals("free",api.current(member).plan());
        api.delete(member);
        clearInvocations(play);
        push("subscriptionNotification","order");
        verifyNoInteractions(play);
    }

    @Test void delayedResponseCannotOverwriteNewerRevocation() {
        var user = user("race");
        var account = api.register(user);
        var receipt = new PlayBilling.Receipt(LIFE,"delayed-order");
        when(play.lookup(LIFE,receipt.token(),account.billingId())).thenReturn(new Grant(FOREVER,true));
        api.claim(user,receipt);
        when(play.lookup(LIFE,receipt.token(),account.billingId())).thenAnswer(call -> {
            db.sql("UPDATE nv_play_purchase SET checked_at=?, valid_until=? WHERE token=?")
                .params(OffsetDateTime.now().plusSeconds(1),Instant.EPOCH.atOffset(ZoneOffset.UTC),receipt.token()).update();
            return new Grant(FOREVER,true);
        });
        assertThrows(ResponseStatusException.class,()->api.claim(user,receipt));
        assertEquals("free",api.current(user).plan());
        api.delete(user);
    }

    @Test void apiKeepsWorkingBeforeAndAfterMigrationWithoutRestart() {
        var source = new org.springframework.jdbc.datasource.DriverManagerDataSource(
            "jdbc:h2:mem:legacy;MODE=PostgreSQL;DB_CLOSE_DELAY=-1","sa","");
        var local = JdbcClient.create(source);
        local.sql("""
            CREATE TABLE nv_play_purchase(token varchar primary key,account_id uuid,product varchar,
                valid_until timestamp with time zone,checked_at timestamp with time zone,acknowledged boolean)
            """).update();
        var service = new PlayBilling(local,play,vault,true);
        var id = java.util.UUID.randomUUID();
        var receipt = new PlayBilling.Receipt(SUB,"rolling-order");
        when(play.lookup(SUB,receipt.token(),service.binding("tester"))).thenReturn(
            new Grant(Instant.now().plusSeconds(3600),true,"monthly","renewing"));
        service.claim(id,"tester",receipt);
        assertTrue(service.entitlement(id,"tester",Instant.EPOCH,false,null).until().isAfter(Instant.now()));
        local.sql("ALTER TABLE nv_play_purchase ADD (play_state varchar,play_expires_at timestamp with time zone,base_plan varchar,renewal varchar)").update();
        service.claim(id,"tester",receipt);
        assertEquals("monthly",local.sql("SELECT base_plan FROM nv_play_purchase").query(String.class).single());
    }

    @Test void retainedExpiryNeverRestoresDisabledAccess() {
        var member = user("history");
        var account = api.register(member);
        try {
            String expired = """
                {"externalAccountIdentifiers":{"obfuscatedExternalAccountId":"%s"},
                 "subscriptionState":"SUBSCRIPTION_STATE_EXPIRED",
                 "lineItems":[{"productId":"nhipvi_premium","offerDetails":{"basePlanId":"yearly"},
                 "expiryTime":"2024-02-29T01:00:00Z"}]}
                """.formatted(account.billingId());
            var past = parse(json.readTree(expired),SUB,account.billingId());
            assertEquals("expired",past.state());
            assertEquals("yearly",past.basePlan());
            assertEquals(Instant.parse("2024-02-29T01:00:00Z"),past.reportedExpiry());
            var hold = parse(json.readTree(expired.replace("EXPIRED","ON_HOLD").replace("2024","2096")),SUB,account.billingId());
            assertNull(PlayBilling.accessEnd(hold,Instant.now()));
            var receipt = new PlayBilling.Receipt(SUB,"history-order");
            when(play.lookup(SUB,receipt.token(),account.billingId())).thenReturn(
                new Grant(Instant.now().plusSeconds(3600),true,"yearly","renewing"),hold,past,
                new Grant(Instant.EPOCH,false));
            api.claim(member,receipt);
            push("subscriptionNotification",receipt.token());
            assertEquals("free",api.current(member).plan());
            assertEquals(1,db.sql("SELECT count(*) FROM nv_play_purchase WHERE token='history-order' AND valid_until IS NULL AND play_state='on_hold' AND play_expires_at > now()").query(Integer.class).single());
            push("subscriptionNotification",receipt.token());
            assertEquals(past.reportedExpiry(),db.sql("SELECT valid_until FROM nv_play_purchase WHERE token='history-order'").query(OffsetDateTime.class).single().toInstant());
            assertEquals("expired",api.current(member).premiumKind());
            push("subscriptionNotification",receipt.token());
            assertEquals(past.reportedExpiry(),db.sql("SELECT play_expires_at FROM nv_play_purchase WHERE token='history-order'").query(OffsetDateTime.class).single().toInstant());
            assertEquals("free",api.current(member).plan());
        } finally { api.delete(member); }
    }

    @Test void statesAndOwnership() {
        String sub = """
            {"externalAccountIdentifiers":{"obfuscatedExternalAccountId":"a"},
             "subscriptionState":"SUBSCRIPTION_STATE_CANCELED",
             "lineItems":[{"productId":"nhipvi_premium","offerDetails":{"basePlanId":"yearly"},
             "expiryTime":"2032-01-02T00:00:00Z"}]}
            """;
        assertEquals(Instant.parse("2032-01-02T00:00:00Z"),parse(json.readTree(sub),SUB,"a").until());
        assertEquals("cancelled",parse(json.readTree(sub),SUB,"a").renewal());
        assertEquals("yearly",parse(json.readTree(sub),SUB,"a").basePlan());
        String active = sub.replace("CANCELED","ACTIVE").replace("yearly","monthly")
            .replace("\"expiryTime\"", "\"autoRenewingPlan\":{\"autoRenewEnabled\":true},\"expiryTime\"");
        assertEquals("renewing",parse(json.readTree(active),SUB,"a").renewal());
        assertEquals("monthly",parse(json.readTree(active),SUB,"a").basePlan());
        assertEquals("grace",parse(json.readTree(sub.replace("CANCELED","IN_GRACE_PERIOD")),SUB,"a").renewal());
        assertNull(parse(json.readTree(sub.replace("CANCELED","ACTIVE")),SUB,"a").renewal());
        assertThrows(ResponseStatusException.class,()->parse(json.readTree(sub),SUB,"b"));
        for (String state : new String[]{"ON_HOLD","PENDING","EXPIRED","PAUSED"})
            assertEquals(Instant.EPOCH,parse(json.readTree(sub.replace("CANCELED",state)),SUB,"a").until());
        String life = """
            {"obfuscatedExternalAccountId":"a","purchaseStateContext":{"purchaseState":"PURCHASED"},
            "productLineItem":[{"productId":"nhipvi_lifetime"}]}
            """;
        assertEquals(FOREVER,parse(json.readTree(life),LIFE,"a").until());
        assertEquals(Instant.EPOCH,parse(json.readTree(life.replace("PURCHASED","PENDING")),LIFE,"a").until());
        assertEquals(Instant.EPOCH,parse(json.readTree(life.replace("nhipvi_lifetime","other")),LIFE,"a").until());
    }

    @Test void refreshDetectsCancellationWithoutRemovingPaidTime() {
        var customer = user("member");
        var account = api.register(customer);
        var expiry = Instant.now().plusSeconds(600).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        var receipt = new PlayBilling.Receipt(SUB,"test-monthly");
        when(play.lookup(SUB,receipt.token(),account.billingId())).thenReturn(
            new Grant(expiry,true,"monthly","renewing"),
            new Grant(expiry,true,"monthly","cancelled"),
            new Grant(Instant.EPOCH,true));
        assertEquals("renewing",api.claim(customer,receipt).renewal());
        var stopped = api.details(customer,true);
        assertEquals("cancelled",stopped.renewal());
        assertEquals("monthly",stopped.premiumKind());
        assertEquals(expiry,stopped.premiumUntil());
        assertEquals("premium",stopped.plan());
        var expired = api.details(customer,true);
        assertEquals("expired",expired.premiumKind());
        assertEquals("free",expired.plan());
        assertNull(expired.renewal());
    }

    @Test void disabledInvalidPendingAndRetry() {
        var identity=user("retry");
        var account=api.register(identity);
        var receipt=new PlayBilling.Receipt(LIFE,"test-life");
        var disabled=new PlayBilling(db,play,vault,false);
        assertNull(disabled.binding("retry"));
        assertThrows(ResponseStatusException.class,()->disabled.claim(account.accountId(),"retry",receipt));
        assertThrows(ResponseStatusException.class,()->api.claim(identity,new PlayBilling.Receipt("bogus","x")));
        verifyNoInteractions(play);
        when(play.lookup(LIFE,receipt.token(),account.billingId()))
            .thenReturn(new Grant(Instant.EPOCH,false),new Grant(FOREVER,false));
        assertThrows(ResponseStatusException.class,()->api.claim(identity,receipt));
        verify(play,never()).acknowledge(LIFE,receipt.token());
        doThrow(new ResponseStatusException(org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE))
            .doNothing().when(play).acknowledge(LIFE,receipt.token());
        assertThrows(ResponseStatusException.class,()->api.claim(identity,receipt));
        assertEquals(FOREVER,api.current(identity).premiumUntil());
        assertEquals("lifetime",api.current(identity).premiumKind());
        verify(play,times(2)).acknowledge(LIFE,receipt.token());
    }

    @Test void renewalRefundManualAndDeletion() {
        var alice=user("alice");
        var account=api.register(alice);
        var receipt=new PlayBilling.Receipt(SUB,"test-sub");
        var later=Instant.now().plusSeconds(5000).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        when(play.lookup(SUB,receipt.token(),account.billingId()))
            .thenReturn(new Grant(later,false),new Grant(later,true),
                        new Grant(later.plusSeconds(5000),true),new Grant(Instant.EPOCH,true));
        assertEquals("premium",api.claim(alice,receipt).plan());
        assertEquals(later,api.claim(alice,receipt).premiumUntil());
        verify(play).acknowledge(SUB,receipt.token());
        var bob=api.register(user("bob"));
        when(play.lookup(SUB,receipt.token(),bob.billingId())).thenReturn(new Grant(later,true));
        assertThrows(ResponseStatusException.class,()->api.claim(user("bob"),receipt));
        db.sql("UPDATE nv_play_purchase SET checked_at=? WHERE token='test-sub'").param(OffsetDateTime.now().minusHours(1)).update();
        assertEquals(later.plusSeconds(5000),api.current(alice).premiumUntil());
        db.sql("UPDATE nv_play_purchase SET checked_at=? WHERE token='test-sub'").param(OffsetDateTime.now().minusHours(1)).update();
        assertEquals("free",api.current(alice).plan());
        db.sql("INSERT INTO nv_premium(account_id,valid_until) VALUES (?,?)").params(account.accountId(),later.atOffset(ZoneOffset.UTC)).update();
        assertEquals(later,api.current(alice).premiumUntil());
        assertEquals("manual",api.current(alice).premiumKind());
        api.delete(alice);
        assertEquals(0,db.sql("SELECT count(*) FROM nv_play_purchase WHERE token='test-sub'").query(Integer.class).single());
    }
}
