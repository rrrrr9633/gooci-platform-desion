package com.gooci.console.service;

import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static com.gooci.console.service.ToolAccess.*;

@Service
public class ToolReviews {
    private final ToolAccess access;
    private final JdbcTemplate db;
    public ToolReviews(ToolAccess access, JdbcTemplate db) { this.access=access; this.db=db; }

    public record Review(String reviewId,String projectId,String appCode,String appName,String authorId,
                         int baseRevision,String status,Timestamp submittedAt,Timestamp reviewedAt,
                         String reviewerId,String reason) {}
    public record Verdict(boolean approve,String reason) {}
    public List<Review> list(boolean mine) {
        var actor = access.current(!mine,false);
        return db.query("""
            SELECT ID,OPEN_ID,APP_CODE,APP_NAME,AUTHOR_ID,BASE_REVISION,REVIEW_STATUS,
                   SUBMITTED_AT,REVIEWED_AT,REVIEWER_ID,REASON FROM TM_TOOL_REVIEW
            WHERE TS_ENTER_ID=? AND (?=0 OR AUTHOR_ID=?) ORDER BY SUBMITTED_AT DESC,ID
            """,(r,n)->new Review(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getString(5),
                r.getInt(6),r.getString(7),r.getTimestamp(8),r.getTimestamp(9),r.getString(10),r.getString(11)),
                actor.enterprise(),mine ? 1 : 0,actor.userId());
    }

    static void ensureIdle(JdbcTemplate db,String enterprise,String id) {
        if (!db.queryForList("""
            SELECT ID FROM TM_TOOL_REVIEW WHERE TS_ENTER_ID=? AND OPEN_ID=? AND REVIEW_STATUS='PENDING' FOR UPDATE
            """,String.class,enterprise,id).isEmpty()) throw conflict();
    }

    // Called only under the enterprise and project locks, after deployment and author verification.
    static boolean publication(JdbcTemplate db,String enterprise,String id,String user,String code,
                               String name,String target,String live,boolean offline,boolean admin) {
        if (target.length()>300) throw invalid();
        ensureIdle(db,enterprise,id);
        if (live==null && !offline) {
            db.update("INSERT INTO TM_TOOL_POLICY(TS_ENTER_ID,OPEN_ID,OWNER_ID,PERSONAL) VALUES(?,?,?,'1')",
                    enterprise,id,user);
            return false;
        }
        var personal = db.queryForList("""
            SELECT PERSONAL FROM TM_TOOL_POLICY WHERE TS_ENTER_ID=? AND OPEN_ID=? FOR UPDATE
            """,String.class,enterprise,id);
        if (personal.contains("1")) return false;
        if (offline) {
            if (!admin) throw denied();
            return false;
        }
        if (target.equals(live)) throw conflict();
        db.update(ToolUpsert.PUBLICATION.sql(db),enterprise,id,user);
        submit(db,enterprise,id,user,code,name,target);
        return true;
    }
    private static String submit(JdbcTemplate db,String enterprise,String id,String author,String code,String name,String target) {
        String review = UUID.randomUUID().toString();
        if (db.update("""
            INSERT INTO TM_TOOL_REVIEW(ID,TS_ENTER_ID,OPEN_ID,AUTHOR_ID,APP_CODE,APP_NAME,TARGET_URL,BASE_REVISION,REVIEW_STATUS)
            SELECT ?,TS_ENTER_ID,OPEN_ID,OWNER_ID,?,?,?,REVISION_NO,'PENDING' FROM TM_TOOL_POLICY
            WHERE TS_ENTER_ID=? AND OPEN_ID=? AND OWNER_ID=?
            """,review,code,name,target,enterprise,id,author)!=1) throw conflict();
        return review;
    }
    @Transactional
    public String push(String projectId) {
        var a=access.current(false,true);
        var t=access.tools(a).stream().filter(x->x.id().equals(projectId) && x.personal() && x.usable(a))
                .findFirst().orElseThrow(ToolAccess::denied);
        ensureIdle(db,a.enterprise(),projectId);
        String url=db.queryForObject("SELECT TARGET_URL FROM TM_APP_OPEN WHERE ID=? AND TS_ENTER_ID=? AND IS_DELETE='0' FOR UPDATE",
                String.class,projectId,a.enterprise());
        return submit(db,a.enterprise(),projectId,a.userId(),t.appCode(),t.appName(),url);
    }
    @Transactional
    public void decide(String id,Verdict v) {
        var a=access.current(true,true);
        if (v.reason()!=null && v.reason().length()>500) throw invalid();
        record Candidate(String open,String author,String name,String target,int revision,String code) {}
        var rows=db.query("""
            SELECT OPEN_ID,AUTHOR_ID,APP_NAME,TARGET_URL,BASE_REVISION,APP_CODE FROM TM_TOOL_REVIEW
            WHERE ID=? AND TS_ENTER_ID=? AND REVIEW_STATUS='PENDING' FOR UPDATE
            """,(r,n)->new Candidate(r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getInt(5),r.getString(6)),id,a.enterprise());
        if (rows.size()!=1) throw conflict();
        var c=rows.getFirst();
        if (v.approve()) {
            if (db.update("""
                UPDATE TM_TOOL_POLICY SET GENERAL_FLAG=CASE WHEN PERSONAL='1' THEN '1' ELSE GENERAL_FLAG END,
                    PERSONAL='0',REVISION_NO=REVISION_NO+1 WHERE TS_ENTER_ID=? AND OPEN_ID=? AND OWNER_ID=? AND REVISION_NO=?
                """,a.enterprise(),c.open,c.author,c.revision)!=1) throw conflict();
            if (db.update("""
                UPDATE TM_APP_OPEN SET APP_NAME=?,TARGET_URL=?,UPD_TIME=CURRENT_TIMESTAMP,UPD_USR_ID=?
                WHERE TS_ENTER_ID=? AND ID=? AND APP_CODE=? AND IS_DELETE='0'
                """,c.name,c.target,a.userId(),a.enterprise(),c.open,c.code)!=1) throw conflict();
        }
        if (db.update("""
            UPDATE TM_TOOL_REVIEW SET REVIEW_STATUS=?,REVIEWED_AT=CURRENT_TIMESTAMP,REVIEWER_ID=?,REASON=?
            WHERE ID=? AND TS_ENTER_ID=? AND REVIEW_STATUS='PENDING'
            """,v.approve()?"APPROVED":"REJECTED",a.userId(),v.reason(),id,a.enterprise())!=1) throw conflict();
    }
}
