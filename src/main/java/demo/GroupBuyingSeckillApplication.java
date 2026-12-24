package demo;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import cn.dev33.satoken.stp.StpUtil;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.SimpleJdbcInsert;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@SpringBootApplication @EnableScheduling @RestController @RequestMapping("/api") @CrossOrigin
public class GroupBuyingSeckillApplication {
 private final JdbcTemplate db; private final StringRedisTemplate redis; private final ObjectMapper json=new ObjectMapper();
 private final Map<Long,ReentrantLock> localLocks=new ConcurrentHashMap<>(); private final TaskExecutor executor;
 public GroupBuyingSeckillApplication(JdbcTemplate db,StringRedisTemplate redis,TaskExecutor executor){this.db=db;this.redis=redis;this.executor=executor;}
 public static void main(String[] args){SpringApplication.run(GroupBuyingSeckillApplication.class,args);}
 @Bean static TaskExecutor eventExecutor(){ThreadPoolTaskExecutor e=new ThreadPoolTaskExecutor();e.setCorePoolSize(2);e.setMaxPoolSize(4);e.setQueueCapacity(80);e.setThreadNamePrefix("campaign-task-");e.initialize();return e;}
 @PostMapping("/login") public Map<String,Object> login(@RequestBody Map<String,String> b){String username=Objects.toString(b.get("username"),"").trim(),password=Objects.toString(b.get("password"),"");if(username.isBlank()||password.length()<4)throw new IllegalArgumentException("请输入用户名和至少 4 位密码");String hash=sha(password);List<Map<String,Object>> rows=db.queryForList("SELECT id,password_hash FROM users WHERE username=?",username);long id;if(rows.isEmpty()){id=new SimpleJdbcInsert(db).withTableName("users").usingGeneratedKeyColumns("id").executeAndReturnKey(Map.of("username",username,"password_hash",hash)).longValue();}else{if(!hash.equals(rows.get(0).get("password_hash")))throw new IllegalArgumentException("密码不正确");id=((Number)rows.get(0).get("id")).longValue();}StpUtil.login(id);return Map.of("token",StpUtil.getTokenValue(),"username",username,"user_id",id);}
 @GetMapping("/me") public Map<String,Object> me(){Object id=StpUtil.getLoginId();return db.queryForMap("SELECT id,username,created_at FROM users WHERE id=?",Long.parseLong(id.toString()));}
 @PostMapping("/logout") public Map<String,Object> logout(){StpUtil.logout();return Map.of("ok",true);}
 @GetMapping("/goods") public List<Map<String,Object>> goods(){return db.queryForList("SELECT * FROM goods ORDER BY id DESC");}
 @PostMapping("/goods") public Map<String,Object> addGoods(@RequestBody Map<String,Object> b){Number id=new SimpleJdbcInsert(db).withTableName("goods").usingGeneratedKeyColumns("id").executeAndReturnKey(Map.of("name",b.get("name"),"description",b.getOrDefault("description",""),"original_price",b.get("original_price"),"image_url",b.getOrDefault("image_url","")));return Map.of("id",id.longValue());}
 @GetMapping("/campaigns") public List<Map<String,Object>> campaigns(){try{String cached=redis.opsForValue().get("campaigns:list");if(cached!=null)return json.readValue(cached,new TypeReference<>(){});}catch(Exception ignored){}List<Map<String,Object>> rows=db.queryForList("SELECT c.*,g.name goods_name,g.description,g.original_price FROM campaigns c JOIN goods g ON g.id=c.goods_id ORDER BY c.id DESC");try{redis.opsForValue().set("campaigns:list",json.writeValueAsString(rows),Duration.ofSeconds(20));}catch(Exception ignored){}return rows;}
 @PostMapping("/campaigns") public Map<String,Object> addCampaign(@RequestBody Map<String,Object> b){Number id=new SimpleJdbcInsert(db).withTableName("campaigns").usingGeneratedKeyColumns("id").executeAndReturnKey(Map.of("goods_id",b.get("goods_id"),"title",b.get("title"),"group_price",b.get("group_price"),"stock",b.get("stock"),"quota",b.getOrDefault("quota",1),"start_at",b.get("start_at"),"end_at",b.get("end_at"),"status","未开始"));clearCache();return Map.of("id",id.longValue());}
 @PostMapping("/seckill/{id}") @Transactional public Map<String,Object> seckill(@PathVariable long id,@RequestBody(required=false) Map<String,Object> body){StpUtil.checkLogin();long user=Long.parseLong(StpUtil.getLoginId().toString());int quantity=body==null?1:Integer.parseInt(String.valueOf(body.getOrDefault("quantity",1)));if(quantity<1)throw new IllegalArgumentException("购买数量必须大于零");ReentrantLock lock=localLocks.computeIfAbsent(id,x->new ReentrantLock());lock.lock();String key="seckill:lock:"+id,token=UUID.randomUUID().toString();boolean redisLock=false;try{try{Boolean acquired=redis.opsForValue().setIfAbsent(key,token,Duration.ofSeconds(10));if(Boolean.FALSE.equals(acquired))throw new IllegalArgumentException("活动正在处理，请稍后重试");redisLock=Boolean.TRUE.equals(acquired);}catch(IllegalArgumentException e){throw e;}catch(Exception ignored){}Integer quota=db.queryForObject("SELECT quota FROM campaigns WHERE id=?",Integer.class,id);if(quota==null)throw new IllegalArgumentException("活动不存在");Integer bought=db.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM orders WHERE user_id=? AND campaign_id=?",Integer.class,user,id);if((bought==null?0:bought)+quantity>quota)throw new IllegalArgumentException("超过每人限购数量");int changed=db.update("UPDATE campaigns SET stock=stock-? WHERE id=? AND stock>=? AND start_at<=NOW() AND end_at>=NOW() AND status='进行中'",quantity,id,quantity);if(changed!=1)throw new IllegalArgumentException("活动未开始、已结束或库存不足");db.update("INSERT INTO order_locks(user_id,campaign_id) VALUES(?,?) ON DUPLICATE KEY UPDATE user_id=user_id",user,id);Map<String,Object> c=db.queryForMap("SELECT group_price FROM campaigns WHERE id=?",id);java.math.BigDecimal total=((java.math.BigDecimal)c.get("group_price")).multiply(java.math.BigDecimal.valueOf(quantity));long orderId=new SimpleJdbcInsert(db).withTableName("orders").usingGeneratedKeyColumns("id").executeAndReturnKey(Map.of("order_no","TG"+System.currentTimeMillis()+"-"+user,"user_id",user,"campaign_id",id,"quantity",quantity,"total",total,"status","待支付")).longValue();clearCache();return Map.of("order_id",orderId,"total",total,"status","待支付");}finally{if(redisLock)try{if(token.equals(redis.opsForValue().get(key)))redis.delete(key);}catch(Exception ignored){}lock.unlock();}}
 @GetMapping("/orders") public List<Map<String,Object>> orders(){StpUtil.checkLogin();return db.queryForList("SELECT o.*,c.title campaign_title,g.name goods_name FROM orders o JOIN campaigns c ON c.id=o.campaign_id JOIN goods g ON g.id=c.goods_id WHERE o.user_id=? ORDER BY o.id DESC",Long.parseLong(StpUtil.getLoginId().toString()));}
 @GetMapping("/stats") public Map<String,Object> stats(){return Map.of("campaigns",db.queryForObject("SELECT COUNT(*) FROM campaigns",Integer.class),"active",db.queryForObject("SELECT COUNT(*) FROM campaigns WHERE status='进行中'",Integer.class),"orders",db.queryForObject("SELECT COUNT(*) FROM orders",Integer.class),"sold",db.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM orders",Integer.class));}
 @Scheduled(fixedDelay=60000) public void refreshCampaignStatus(){executor.execute(()->{db.update("UPDATE campaigns SET status='未开始' WHERE start_at>NOW() AND status<>'已结束'");db.update("UPDATE campaigns SET status='已结束' WHERE end_at<NOW() AND status<>'已结束'");db.update("UPDATE campaigns SET status='进行中' WHERE start_at<=NOW() AND end_at>=NOW() AND stock>0 AND status='未开始'");clearCache();});}
 private void clearCache(){try{redis.delete("campaigns:list");}catch(Exception ignored){}}
 private String sha(String s){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}catch(Exception e){throw new IllegalStateException(e);}}
}
