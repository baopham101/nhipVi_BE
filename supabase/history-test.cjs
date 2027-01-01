// Run with NODE_PATH pointing to a temporary installation of @electric-sql/pglite.
const { PGlite } = require('@electric-sql/pglite');
const assert = require('node:assert/strict');
const { readFileSync } = require('node:fs');
const sql = name => readFileSync(require('node:path').join(__dirname,name),'utf8');

async function test() {
    const db = new PGlite();
    const rows = async query => (await db.query(query)).rows;
    const count = async () => (await rows('SELECT count(*)::int AS n FROM nhipvi.nv_play_history'))[0].n;
    await db.exec(`
        CREATE ROLE nhipvi_api; CREATE ROLE anon; CREATE ROLE authenticated; CREATE ROLE service_role;
        CREATE SCHEMA nhipvi; GRANT USAGE ON SCHEMA nhipvi TO nhipvi_api;
        CREATE TABLE nhipvi.nv_account(id UUID PRIMARY KEY);
        INSERT INTO nhipvi.nv_account VALUES(gen_random_uuid());
    `);
    await db.exec(sql('billing.sql'));
    await db.exec(`
        INSERT INTO nhipvi.nv_play_purchase SELECT 'old',id,'nhipvi_premium','epoch',now(),true FROM nhipvi.nv_account;
        INSERT INTO nhipvi.nv_play_purchase SELECT 'live',id,'nhipvi_premium','2033-01-01',now(),true FROM nhipvi.nv_account;
    `);
    await db.exec(sql('billing-history.sql'));
    await db.exec(sql('billing-history.sql'));
    assert.equal(await count(),2);
    assert.deepEqual(await rows("SELECT valid_until,play_expires_at FROM nhipvi.nv_play_purchase WHERE token='old'"),
        [{valid_until:null,play_expires_at:null}]);
    assert.equal((await rows("SELECT valid_until FROM nhipvi.nv_play_purchase WHERE token='live'"))[0].valid_until.toISOString(),'2033-01-01T00:00:00.000Z');
    await db.exec(`
        SET ROLE nhipvi_api;
        UPDATE nhipvi.nv_play_purchase SET checked_at=now();
        UPDATE nhipvi.nv_play_purchase SET play_state='active',base_plan='yearly',renewal='renewing',
          play_expires_at='2034-01-01',valid_until='2034-01-01' WHERE token='live';
        UPDATE nhipvi.nv_play_purchase SET checked_at=now(),play_state='active' WHERE token='live';
        UPDATE nhipvi.nv_play_purchase SET play_state='cancelled',renewal='cancelled' WHERE token='live';
        UPDATE nhipvi.nv_play_purchase SET play_state='expired',valid_until=NULL WHERE token='live';
        RESET ROLE;
    `);
    assert.equal(await count(),5);
    assert.equal((await rows("SELECT play_expires_at FROM nhipvi.nv_play_history WHERE play_state='expired'"))[0].play_expires_at.toISOString(),'2034-01-01T00:00:00.000Z');
    for(const user of ['anon','authenticated','service_role','nhipvi_api']) {
        assert.equal((await rows("SELECT has_table_privilege('"+user+"','nhipvi.nv_play_history','SELECT,INSERT,UPDATE,DELETE') AS allowed"))[0].allowed,false);
    }
    await db.exec(sql('billing-vault.sql'));
    await db.exec(sql('billing-vault.sql'));
    await db.exec(`
        SET ROLE nhipvi_api;
        BEGIN;
        SELECT key_check FROM nhipvi.nv_play_vault WHERE id=1 FOR UPDATE;
        UPDATE nhipvi.nv_play_vault SET key_check='v1.mock.verifier' WHERE id=1;
        UPDATE nhipvi.nv_play_purchase SET token='sha256:'||repeat('a',64),token_cipher='v1.mock.one' WHERE token='old';
        UPDATE nhipvi.nv_play_purchase SET token='sha256:'||repeat('b',64),token_cipher='v1.mock.two' WHERE token='live';
        COMMIT;
    `);
    await assert.rejects(db.exec("UPDATE nhipvi.nv_play_purchase SET token_cipher=NULL"), /Protected Play token/);
    await assert.rejects(db.exec("UPDATE nhipvi.nv_play_vault SET key_check=NULL"), /already initialized/);
    await assert.rejects(db.exec("INSERT INTO nhipvi.nv_play_purchase(token,account_id,product,checked_at,acknowledged) SELECT 'clear',account_id,product,now(),true FROM nhipvi.nv_play_purchase LIMIT 1"),/Protected Play token/);
    await db.exec('RESET ROLE');
    await db.exec(sql('billing-vault.sql'));
    assert.equal(await count(),5);
    await db.exec('DELETE FROM nhipvi.nv_account');
    assert.equal(await count(),0);
    await db.close();
    console.log('PostgreSQL history checks passed');
}
test().catch(error => { console.error(error.message); process.exitCode=1; });
