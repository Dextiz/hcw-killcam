package se.sandr.killcam;

import com.google.gson.*;
import java.math.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import lombok.*;
import net.runelite.api.ItemContainer;
import net.runelite.api.gameval.ItemID;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.game.ItemManager;
import net.runelite.client.util.QuantityFormatter;
import okhttp3.*;

final class LocalBankValue{
private static final MathContext DISPLAY_PRECISION=new MathContext(3,RoundingMode.DOWN);
private static final String HCW_PRICES="https://hcw.sandr.se/api/prices";
private static final int MAX_RESPONSE=2_000_000;
private final ClientThread game;
private final ItemManager items;
private final Gson gson;
private final OkHttpClient http;
private Map<Integer,Long>bank=Map.of(),prices=Map.of();
private Call request;
private long nextRefresh;
private volatile Estimate estimate;

@Inject LocalBankValue(ClientThread game,ItemManager items,Gson gson,OkHttpClient http){
 this.game=game; this.items=items;
 this.gson=gson; this.http=Network.timed(http,15);
}

void remember(String player,ItemContainer container,boolean online){
 Map<Integer,Long>snapshot=new HashMap<>();
 for(var item:container.getItems()){
   if(item==null) continue;
   int id=item.getId(),quantity=item.getQuantity();
   if(id<=0||quantity<=0||id==ItemID.BANK_FILLER) continue;
   if(currencyValue(id)==0){
     if(items.getItemComposition(id).getPlaceholderTemplateId()!=-1) continue;
     id=items.canonicalize(id);
     if(!items.getItemComposition(id).isTradeable()) continue;
   }
   snapshot.merge(id,(long)quantity,Long::sum);
 }
 bank=snapshot;
 estimate=estimate(player.replace('\u00a0',' ').strip());
 if(online) refreshIfNeeded();
}

Report reportFor(String name,boolean hcw){
 Estimate current=estimate;
 return hcw&&current!=null&&current.owner.equalsIgnoreCase(name.replace('\u00a0',' ').strip())
    ?current.report:null;
}

static String label(Report report){
 if(report==null) return "-";
 return (report.partial?"~":"")+bankAmount(report.gp);
}

static String bankAmount(long gp){
 if(gp<1000) return Long.toString(gp);
 int tier=Math.min(4,(Long.toString(gp).length()-1)/3);
 var value=BigDecimal.valueOf(gp,3*tier);
 value=value.compareTo(BigDecimal.TEN)<0?value.round(DISPLAY_PRECISION):value.setScale(0,RoundingMode.HALF_UP);
 if(tier<4&&value.intValue()==1000) return "1"+"KMBT".charAt(tier);
 return value.stripTrailingZeros().toPlainString()+"KMBT".charAt(tier-1);
}

static String amount(long gp){
 if(gp<1_000_000) return QuantityFormatter.quantityToStackSize(gp);
 BigDecimal value=BigDecimal.valueOf(gp).round(DISPLAY_PRECISION).stripTrailingZeros();
 int digits=value.precision()-value.scale();
 if(digits<=9) return value.movePointLeft(6).toPlainString()+"M";
 if(digits<=12) return value.movePointLeft(9).toPlainString()+"B";
 if(digits<=15) return value.movePointLeft(12).toPlainString()+"T";
 return value.toString();
}

void stop(){
 cancelRefresh();
 bank=Map.of();
 estimate=null;
}

void cancelRefresh(){
 if(request!=null) request.cancel();
 request=null;
}

void refreshIfNeeded(){
 if(estimate==null||request!=null||System.currentTimeMillis()<nextRefresh
    ||bank.keySet().stream().allMatch(id->currencyValue(id)!=0)) return;
 Request query=new Request.Builder().url(HCW_PRICES)
     .header("User-Agent",KillCamPlugin.NAME+" by SANDR (RuneLite HCW price estimate)")
     .header("Accept","application/json").build();
 Call call=request=http.newCall(query);
 Network.response(call,response->Network.json(response,MAX_RESPONSE,
     json->parsePrices(gson.fromJson(json,JsonObject.class).getAsJsonObject("data"))))
     .whenComplete((quotes,error)->game.invokeLater(()->{
       if(request!=call) return;
       request=null;
       boolean valid=quotes!=null&&!quotes.isEmpty();
       nextRefresh=System.currentTimeMillis()+TimeUnit.MINUTES.toMillis(valid?30:1);
       if(valid){
         prices=quotes;
         estimate=estimate(estimate.owner);
       }
     }));
}

static Map<Integer,Long>parsePrices(JsonObject data){
 Map<Integer,Long>quotes=new HashMap<>();
 for(var entry:data.entrySet()){
   if(!entry.getValue().isJsonObject()) continue;
   var quote=entry.getValue().getAsJsonObject();
   long buy=side(quote,"high"),sell=side(quote,"low");
   long price=buy==0||sell==0?Math.max(buy,sell) :(buy+sell)/2;
   if(price>0) quotes.put(Integer.parseInt(entry.getKey()),price);
 }
 return quotes;
}

private static long side(JsonObject quote,String side){
 var value=quote.get(side);
 return value!=null&&value.isJsonPrimitive()?Math.max(0,value.getAsInt()):0;
}

private static int currencyValue(int id){
 return id==ItemID.COINS?1:id==ItemID.PLATINUM?1000:0;
}

private Estimate estimate(String owner){
 long total=0;
 boolean partial=false;
 for(var stack:bank.entrySet()){
   int id=stack.getKey();
   long price=currencyValue(id);
   if(price==0) price=prices.isEmpty()?Math.max(0,items.getItemPrice(id)):prices.getOrDefault(id,0L);
   if(price==0) partial=true;
   else {
     long count=stack.getValue();
     total=count>(Long.MAX_VALUE-total)/price?Long.MAX_VALUE:total+count*price;
   }
 }
 return new Estimate(owner,total==0&&partial?null:new Report(total,partial));
}

@AllArgsConstructor
private static final class Estimate{
 final String owner;
 final Report report;
}

@AllArgsConstructor
static final class Report{
 final long gp;
 final boolean partial;
}
}
