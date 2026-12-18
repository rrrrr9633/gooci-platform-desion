package com.gooci.console.service;

import org.springframework.stereotype.Service;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import java.util.concurrent.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import static com.gooci.console.service.SkillLibrary.require;

/** Dedicated rootless runner socket only. Never use the application host's default daemon. */
@Service
public class SkillRunner {
    private final JdbcTemplate db;
    private final Semaphore permits = new Semaphore(2, true);
    private final Semaphore capacity = new Semaphore(18);
    private record Job(String tenant, String user, UUID task, UUID revision) {}
    private final ConcurrentMap<Job, FutureTask<String>> active = new ConcurrentHashMap<>();

    private final ExchangeGuard guard;
    private final ExchangeFiles files;
    private final org.springframework.transaction.support.TransactionTemplate tx;
    private static final int TEXT_LIMIT = 16384;
    private static final String FILE_HEADER = "GOOCI_FILES_V1\n";

    public SkillRunner(JdbcTemplate db, ExchangeGuard guard, ExchangeFiles files,
                       org.springframework.transaction.PlatformTransactionManager manager) {
        this.db=db;
        this.guard=guard;
        this.files=files;
        this.tx=new org.springframework.transaction.support.TransactionTemplate(manager);
    }
    private record Entry(boolean python,int memory,int seconds,byte[] archive) {}

    // Identity must come from the authenticated caller, not the request body.
    public boolean cancel(String tenant, String user, UUID task, UUID revision) {
        var pending = active.get(new Job(tenant,user,task,revision));
        return pending != null && pending.cancel(true);
    }

    String run(String tenant,String user,UUID task,UUID revision,String input,ExchangeGuard.Scope scope) {
        require(tenant!=null && user!=null && task!=null && revision!=null,"缺少任务身份");
        require(input!=null && input.length()<=8192,"脚本输入超长");
        if(scope!=null) {
            require(tenant.equals(scope.owner().tenant()) && user.equals(scope.owner().user())
                    && task.equals(scope.task()) && revision.equals(scope.version()),"脚本与任务不匹配");
            guard.active(scope,false);
            guard.grants(scope,false);
        }
        var key = new Job(tenant,user,task,revision);
        var pending = new FutureTask<String>(() -> {
            if (!permits.tryAcquire(30,TimeUnit.SECONDS)) {
                end(key,"timeout");
                throw new IllegalStateException("沙箱排队超时");
            }
            try {
                return execute(tenant,user,task,revision,input,scope);
            } finally {
                permits.release();
            }
        });
        require(capacity.tryAcquire(),"沙箱队列已满，请稍后重试");
        boolean inserted=false;
        try {
            require(active.putIfAbsent(key,pending)==null,"该版本已在本次任务中排队或运行");
            inserted=db.update("INSERT INTO gooci_console.tr_ai_script_run(enterprise_id,user_id,task_id,revision_id,state) VALUES(?,?,?,?,'queued') ON CONFLICT DO NOTHING",tenant,user,task,revision)==1;
            require(inserted,"任务已执行，请勿重复提交");
            pending.run();
            return pending.get();
        } catch (CancellationException ex) {
            throw new IllegalStateException("任务已取消");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("任务已中断");
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof RuntimeException cause) throw cause;
            throw new IllegalStateException("沙箱任务未完成");
        } finally {
            active.remove(key,pending);
            capacity.release();
            if (inserted) end(key,pending.isCancelled() || Thread.currentThread().isInterrupted() ? "cancelled" : "failed");
        }
    }

    private void end(Job job,String state) {
        db.update("UPDATE gooci_console.tr_ai_script_run SET state=?,finished_at=now() WHERE enterprise_id=? AND user_id=? AND task_id=? AND revision_id=? AND state IN ('queued','running')",state,job.tenant(),job.user(),job.task(),job.revision());
    }

    private boolean authorized(String tenant,String user,UUID revision,Entry entry,ExchangeGuard.Scope scope) {
        if(scope!=null) {
            guard.active(scope,false);
            guard.member(scope.owner(),false);
            guard.grants(scope,false);
        }
        return !db.queryForList("""
            SELECT 1 FROM gooci_console.available_ai_skills(?,?) a
            JOIN gooci_console.tr_ai_skill_review d ON d.revision_id=a.revision_id
            WHERE a.revision_id=? AND d.approved AND d.run_python=? AND d.run_js<>d.run_python
            AND d.memory_mb=? AND d.timeout_s=?
            """,tenant,user,revision,entry.python(),entry.memory(),entry.seconds()).isEmpty();
    }

    // Never hold database locks while running untrusted code. Lock and revalidate both
    // sides of the pipe independently, including all file writes in one transaction.
    private String transfer(ExchangeGuard.Scope scope, java.util.function.Function<ExchangeGuard.Grants,String> io) {
        return tx.execute(status -> {
            guard.member(scope.owner(),true);
            guard.active(scope,true);
            var result=io.apply(guard.grants(scope,true));
            guard.member(scope.owner(),false);
            guard.active(scope,false);
            require(!Thread.currentThread().isInterrupted(),"任务已取消");
            return result;
        });
    }

    private String stdout(ExchangeGuard.Scope scope,ExchangeGuard.Grants grants,byte[] bytes) {
        String raw=ExchangeCodec.utf8(bytes);
        if(!raw.startsWith(FILE_HEADER)) {
            require(bytes.length<=TEXT_LIMIT,"文本输出超过 16 KiB");
            return raw;
        }
        require(grants.output(),"未授权成果输出");
        var envelope=ExchangeCodec.parse(raw.substring(FILE_HEADER.length()));
        ExchangeCodec.fields(envelope,"output","files");
        String text=envelope.path("output").textValue();
        require(text!=null && text.getBytes(StandardCharsets.UTF_8).length<=TEXT_LIMIT,"脚本输出无效");
        var results=envelope.path("files");
        require(results.isArray() && results.size()>0 && results.size()<=4,"成果数量无效");
        for(var file:results) files.store(scope,file,false,"sandbox");
        return text;
    }

    private String execute(String tenant,String user,UUID task,UUID revision,String input,ExchangeGuard.Scope scope) {
        // Fetch the reviewed version only after admission, never from a queued snapshot.
        var entries=db.query("""
            SELECT d.run_python,d.memory_mb,d.timeout_s,r.package_bytes
            FROM gooci_console.available_ai_skills(?,?) a
            JOIN gooci_console.tm_ai_skill_revision r ON r.revision_id=a.revision_id
            JOIN gooci_console.tr_ai_skill_review d ON d.revision_id=r.revision_id
            WHERE r.enterprise_id=? AND r.revision_id=? AND d.approved AND d.run_python<>d.run_js
            """,(rs,i)->new Entry(rs.getBoolean(1),rs.getInt(2),rs.getInt(3),rs.getBytes(4)),tenant,user,tenant,revision);
        require(entries.size()==1,"智能体未获脚本执行权限或审核版本不唯一");
        var e=entries.getFirst();
        String image=System.getenv(e.python()?"GOOCI_RUN_PY_IMAGE":"GOOCI_RUN_JS_IMAGE");
        String socket=System.getenv("GOOCI_RUN_SOCKET");
        require(socket!=null && socket.matches("unix:///run/user/[0-9]+/gooci-runner.sock") && image!=null && image.matches("sha256:[a-f0-9]{64}"),"隔离执行环境未配置");
        require(e.memory()>0 && e.memory()<=512 && e.seconds()>0 && e.seconds()<=60,"审核资源限制超出平台上限");
        require(e.archive()!=null,"缺少审核版本文件");
        String path=e.python()?"scripts/main.py":"scripts/main.js";
        String code=SkillLibrary.unpack(e.archive()).files().stream().filter(f->f.path().equals(path)).findFirst().orElseThrow().content();
        String name="gooci-run-"+UUID.randomUUID();
        boolean recorded=false;
        String status="failed";
        Process child=null;
        try {
            require(ready(e.python()),"隔离执行环境不可用");
            require(db.update("UPDATE gooci_console.tr_ai_script_run SET state='running' WHERE enterprise_id=? AND user_id=? AND task_id=? AND revision_id=? AND state='queued'",tenant,user,task,revision)==1,"任务已结束");
            recorded=true;
            var args=new ArrayList<>(List.of("run","-i","--rm","--name",name,"--pull=never","--runtime=runsc","--network=none","--read-only","--ipc=none","--cap-drop=ALL","--security-opt=no-new-privileges","--user=65534:65534","--pids-limit=32","--cpus=1","--memory="+e.memory()+"m","--memory-swap="+e.memory()+"m","--ulimit=nofile=64:64","--log-driver=none","--tmpfs=/tmp:rw,noexec,nosuid,nodev,size=500m,mode=1777","--workdir=/tmp","--entrypoint=/usr/bin/timeout",image,"-s","KILL",e.seconds()+"s"));
            if(e.python()) args.addAll(List.of("/usr/local/bin/python3","-I","-B","-c","import base64,sys;exec(compile(base64.b64decode(sys.stdin.buffer.readline()),'main.py','exec'))"));
            else args.addAll(List.of("/usr/local/bin/node","-e","const fs=require('fs'),b=Buffer.alloc(1),a=[];while(fs.readSync(0,b,0,1,null)&&b[0]!==10)a.push(b[0]);new Function('require',Buffer.from(Buffer.from(a).toString(),'base64').toString())(require)"));
            status="revoked";
            require(authorized(tenant,user,revision,e,scope),"智能体已撤权");
            String stdin=scope==null ? input : transfer(scope,g -> {
                // In file mode the caller's text must never be mistaken for a trusted file list.
                String body=g.input()?files.stdin(scope,input):input;
                return body.equals(input) ? ExchangeCodec.json(Map.of("input",input,"files",List.of())) : body;
            });
            if(Thread.interrupted()) throw new InterruptedException();
            status="failed";
            child=start(socket,args);
            Process proc=child;
            var data=Base64.getEncoder().encodeToString(code.getBytes(StandardCharsets.UTF_8))+"\n"+stdin;
            int limit=scope==null?TEXT_LIMIT:ExchangeCodec.REQUEST;
            var write=CompletableFuture.runAsync(()->{try(var out=proc.getOutputStream()){out.write(data.getBytes(StandardCharsets.UTF_8));}catch(IOException ex){throw new UncheckedIOException(ex);}});
            var read=CompletableFuture.supplyAsync(()->{try(var in=proc.getInputStream()){return in.readNBytes(limit+1);}catch(IOException ex){throw new UncheckedIOException(ex);}});
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(e.seconds());
            while(!child.waitFor(500,TimeUnit.MILLISECONDS)) {
                if(System.nanoTime()>=deadline){status="timeout";throw new IOException();}
                if(read.isDone() && read.get().length>limit) throw new IOException();
                status="revoked";
                require(authorized(tenant,user,revision,e,scope),"智能体已撤权");
                status="failed";
            }
            if(System.nanoTime()>=deadline){status="timeout";throw new IOException();}
            write.get(1,TimeUnit.SECONDS);
            byte[] bytes=read.get(1,TimeUnit.SECONDS);
            require(bytes.length<=limit && child.exitValue()==0,"脚本失败或输出过大");
            status="revoked";
            require(authorized(tenant,user,revision,e,scope),"智能体已撤权");
            status="failed";
            String result=scope==null ? ExchangeCodec.utf8(bytes) : transfer(scope,g -> stdout(scope,g,bytes));
            status="completed";
            return result;
        } catch(InterruptedException ex){status="cancelled";throw new IllegalStateException("任务已取消");}
        catch(Exception ex){throw new IllegalStateException("隔离脚本执行未完成");}
        finally {
            if(child!=null){
                if(child.isAlive()) child.destroyForcibly();
                try {var cleanup=start(socket,List.of("rm","-f",name));if(!cleanup.waitFor(3,TimeUnit.SECONDS))cleanup.destroyForcibly();}catch(Exception ignored){}
            }
            if(recorded)db.update("UPDATE gooci_console.tr_ai_script_run SET state=?,finished_at=now() WHERE enterprise_id=? AND user_id=? AND task_id=? AND revision_id=?",status,tenant,user,task,revision);
        }
    }
    static boolean ready(boolean python) {
        String socket=System.getenv("GOOCI_RUN_SOCKET");
        String image=System.getenv(python ? "GOOCI_RUN_PY_IMAGE" : "GOOCI_RUN_JS_IMAGE");
        if(socket==null || !socket.matches("unix:///run/user/[0-9]+/gooci-runner.sock") || image==null || !image.matches("sha256:[a-f0-9]{64}")) return false;
        Process inspect=null;
        try {
            verifyRuntime(socket);
            inspect=start(socket,List.of("image","inspect","--format","{{.Id}}",image));
            return inspect.waitFor(1,TimeUnit.SECONDS) && inspect.exitValue()==0 &&
                image.equals(new String(inspect.getInputStream().readNBytes(80),StandardCharsets.US_ASCII).trim());
        } catch(InterruptedException ex) { Thread.currentThread().interrupt(); return false; }
        catch(Exception ex) { return false; }
        finally { if(inspect!=null && inspect.isAlive()) inspect.destroyForcibly(); }
    }
    private static void verifyRuntime(String socket) throws IOException, InterruptedException {
        String format="{{.CgroupVersion}}|{{.CgroupDriver}}|{{.MemoryLimit}}|{{.SwapLimit}}|{{.CpuCfsQuota}}|{{.PidsLimit}}|{{range $name, $runtime := .Runtimes}}{{if eq $name \"runsc\"}}runsc{{end}}{{end}}|{{range .SecurityOptions}}{{println .}}{{end}}";
        var info=start(socket,List.of("info","--format",format));
        try(var stdout=info.getInputStream()) {
            require(info.waitFor(3,TimeUnit.SECONDS) && info.exitValue()==0,"沙箱运行环境不可用");
            byte[] bytes=stdout.readNBytes(4097);
            var fields=new String(bytes,StandardCharsets.UTF_8).split("\\|",8);
            require(bytes.length<=4096 && fields.length==8 && fields[0].equals("2") && fields[1].equals("systemd")
                && fields[2].equals("true") && fields[3].equals("true") && fields[4].equals("true") && fields[5].equals("true")
                && fields[6].equals("runsc") && fields[7].lines().anyMatch("name=rootless"::equals),"沙箱不支持所需隔离或资源限制");
        } finally {
            if(info.isAlive()) info.destroyForcibly();
        }
    }
    private static Process start(String socket,List<String> args)throws IOException {
        var cmd=new ArrayList<>(List.of("/usr/bin/docker","--host",socket));cmd.addAll(args);
        var builder=new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().clear();builder.environment().put("HOME","/nonexistent");
        return builder.start();
    }
}
