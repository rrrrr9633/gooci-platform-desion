package com.gooci.console.service;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ExchangeExpiry {
    private final JdbcTemplate db;
    public ExchangeExpiry(JdbcTemplate db) { this.db=db; }

    @Scheduled(fixedDelay=60000)
    @Transactional
    public void expire() {
        // Access predicates enforce deadlines even while the sweeper is offline.
        db.update("""
            WITH closed AS (
              UPDATE gooci_console.tr_ai_exchange_task SET closed_at=clock_timestamp()
              WHERE closed_at IS NULL AND expires_at<=clock_timestamp() RETURNING *)
            INSERT INTO gooci_console.tr_ai_exchange_audit(deployment_id,enterprise_id,user_id,session_id,task_id,channel,action,outcome)
            SELECT deployment_id,enterprise_id,user_id,session_id,task_id,'system','finish','expired' FROM closed
            """);
        db.update("""
            WITH removed AS (
              DELETE FROM gooci_console.tr_ai_exchange_file WHERE expires_at<=clock_timestamp()
              RETURNING task_id,revision_id,id,kind)
            INSERT INTO gooci_console.tr_ai_exchange_audit(deployment_id,enterprise_id,user_id,session_id,task_id,revision_id,object_id,channel,action,outcome)
            SELECT t.deployment_id,t.enterprise_id,t.user_id,t.session_id,r.task_id,r.revision_id,r.id,'system',r.kind,'expired'
            FROM removed r JOIN gooci_console.tr_ai_exchange_task t USING(task_id)
            """);
        db.update("""
            WITH expired AS (
              UPDATE gooci_console.tr_ai_exchange_proposal SET state='expired',decided_at=clock_timestamp()
              WHERE state='pending' AND expires_at<=clock_timestamp() RETURNING task_id,revision_id,id,operation)
            INSERT INTO gooci_console.tr_ai_exchange_audit(deployment_id,enterprise_id,user_id,session_id,task_id,revision_id,object_id,channel,action,operation,outcome)
            SELECT t.deployment_id,t.enterprise_id,t.user_id,t.session_id,p.task_id,p.revision_id,p.id,'system','proposal',p.operation,'expired'
            FROM expired p JOIN gooci_console.tr_ai_exchange_task t USING(task_id)
            """);
        // Unresolved writes retain their unique replay guard until manually reconciled.
        db.update("DELETE FROM gooci_console.tr_ai_exchange_proposal WHERE state IN ('confirmed','cancelled','expired') AND expires_at<clock_timestamp()-interval '90 days'");
    }
}
