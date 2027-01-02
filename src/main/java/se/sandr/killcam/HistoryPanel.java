package se.sandr.killcam;

import java.awt.*;
import java.awt.image.BufferedImage;
import static java.lang.Math.*;
import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.lang.Integer.parseInt;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.*;
import javax.swing.*;
import javax.swing.Timer;
import static javax.swing.JOptionPane.*;
import javax.swing.event.*;
import net.runelite.api.IconID;
import net.runelite.client.ui.*;
import static net.runelite.client.util.ImageUtil.*;
import net.runelite.client.util.LinkBrowser;
import static java.awt.BorderLayout.*;
import static javax.swing.BorderFactory.*;
import static se.sandr.killcam.SharingNotice.text;
import se.sandr.killcam.Library.Entry;
import se.sandr.killcam.RecentDeaths.*;
import static se.sandr.killcam.RecentDeaths.Delivery.*;
import se.sandr.killcam.ReplayArchiveClient.Order;

final class HistoryPanel extends PluginPanel{
private final Engine engine;
private final Library store;
private final ThreadPoolExecutor io=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,
   new ArrayBlockingQueue<>(32),Engine.daemon("hcw-history"));
private final Map<UUID,Entry>saved=new HashMap<>();
private final Map<UUID,Icon>stills=new LinkedHashMap<>(16,.75f,true);
private final Map<Identity,JLabel>pictures=new LinkedHashMap<>();
final JToggleButton previews=toggle("loottracker/visible_icon.png",16);
private final Timer thumbnails=new Timer(100,e->preview());
private final BiFunction<ReplayClip,BooleanSupplier,CompletableFuture<ReplayScene>>loadScene;
private final Map<Identity,Boolean>pending=new ConcurrentHashMap<>();
private final Set<UUID>requested=new HashSet<>(),seen=new HashSet<>();
private CompletableFuture<Void>sceneReady=CompletableFuture.completedFuture(null);
private final Map<UUID,ReplayArchiveClient.Entry>archive=new LinkedHashMap<>();
private ReplayArchiveClient.Entry cursor;
private static final Cursor HAND=Cursor.getPredefinedCursor(Cursor.HAND_CURSOR);
private static final Font FONT=FontManager.getRunescapeFont();
private static final Color GOLD=new Color(0xefbc61),UNSEEN=new Color(0x332c21);
private static final Icon TOTAL=new ImageIcon(loadImageResource(FontManager.class,"/skill_icons_small/overall.png"),"Total level"),
   CLOCK=new ImageIcon(loadImageResource(FontManager.class,"/net/runelite/client/plugins/timetracking/watch.png"));
private static final BufferedImage ICONS=loadImageResource(HistoryPanel.class,"panel.png");
private static Icon icon(int i){ return new ImageIcon(ICONS.getSubimage(16*i,0,16,16));}
private static final Icon PLAY=icon(0),STAR=icon(2),SAVED=icon(3),SHARE=icon(4),
   SEARCH=icon(5),REFRESH=icon(6),DOWNLOAD=icon(7),DOWNLOADED=icon(8),SORT=icon(9),CLOSE=icon(10),
   PREV=icon(11),NEXT=icon(12),LOCK=icon(13),CLOUD=icon(14),PLUS=icon(15);
private final JPanel rows=new JPanel(new GridLayout(0,1)),filters=new JPanel(new BorderLayout(0,6));
private final JToggleButton recent=new JToggleButton("Recent Deaths",true),local=new JToggleButton("Local"),
   groups=toggle("party/panel_icon.png",17),
   stars=new JToggleButton(SAVED),downloads=new JToggleButton(DOWNLOAD);
private final JButton manage=button("Group settings",this::groupSettings),join=button("Join group",()->enter(false));
private final JPanel settings=new JPanel(new BorderLayout(0,4));
private Group group;
private final JComboBox<Object> rooms=new JComboBox<>();
private Object[] choices;
private String[][] state={};
private final Deque<String>pages=new ArrayDeque<>();
private long version=-1;
private String last;
private final JButton refresh=tool(REFRESH,"Refresh",this::refresh),find=tool(SEARCH,"Search by player",()->searching(true)),
   clear=tool(CLOSE,"Close search",()->searching(false)),sortDownloads=tool(SORT,"Sort downloads",()->menu(false));
private static final String[] SORTS={"Newest","Biggest PK (GP)","Biggest hit","Biggest loss"};
private final JComboBox<String>order=new JComboBox<>(SORTS);
private static final int[] TIMES={0,15,30,60,300,900,1800,3600};
private static final String[] LABELS={"Off","15s","30s","60s","5m","15m","30m","60m"};
private final JButton capture=button("Save buffer",this::capture),
   buffer=tool(CLOCK,"Local buffer before death",()->menu(true));
private IntConsumer saveBuffer;
private final JButton importButton=button("Import Replay",()->importCode(showInputDialog(this,"Replay code")));
private final JTextField search=new JTextField(1);
private Order sort=Order.NEWEST;
final JToggleButton compact=new JToggleButton("Compact");
private final JButton latest=rank(Order.NEWEST,null),levels=rank(Order.TOTAL,TOTAL),gold=rank(Order.BANK,null);
private final JPanel headings=pair(latest,pair(levels,gold));
private final JLabel status=new JLabel(),number=new JLabel();
private final Map<IconID,Icon> badges=new EnumMap<>(IconID.class);
private Icon coins,swords;
private final Timer older=new Timer(240,e->fetch());
private final JButton prev=tool(PREV,"Previous page",()->movePage(-1)),
   next=tool(NEXT,"Next page",()->movePage(1));
private JPanel modes;
private int page,generation,fileOrder;
private long account,restored=-1;
private boolean active,loading,failed,restoring,batching,busy;
private volatile boolean closed;
private static final int SIZE=ReplayArchiveClient.PAGE_SIZE,ROW_HEIGHT=48;

HistoryPanel(Engine engine,Library store,
   BiFunction<ReplayClip,BooleanSupplier,CompletableFuture<ReplayScene>>loadScene){
 super(false);
 this.engine=engine; this.store=store;
 this.loadScene=loadScene;
 setLayout(new BorderLayout(0,6));
 setBorder(createEmptyBorder(8,4,8,4));
 setBackground(ColorScheme.DARK_GRAY_COLOR);
 var group=new ButtonGroup();
 for(var tab:List.of(recent,local,groups,stars)){
   group.add(tab);
   tab.putClientProperty("JButton.buttonType","tab");
   style(tab,"tab.underlineColor: #e9bb64; tab.selectedForeground: #e9bb64; tab.selectedBackground: #463b29; tab.underlineHeight: 2");
   tab.setBorder(createEmptyBorder());
   preferred(tab,tab==local?48:28,29);
   tab.addActionListener(e->{ downloads.setSelected(false); searching(false);});
 }
 recent.setFont(FontManager.getRunescapeBoldFont());
 if(recent.getFontMetrics(recent.getFont()).stringWidth("Recent Deaths")>112) recent.setText("Recent");
 describe(stars,"Starred replays");
 describe(groups,"Private group");
 filters.add(pair(recent,pair(local,pair(groups,stars))),NORTH);
 String hint="Search by player name";
 accessible(search,hint);
 search.setToolTipText(hint+" (Esc to close)");
 search.putClientProperty("JTextField.placeholderText",hint);
 search.putClientProperty("JTextField.leadingIcon",SEARCH);
 search.setVisible(false);
 search.registerKeyboardAction(e->searching(false),KeyStroke.getKeyStroke("ESCAPE"),WHEN_FOCUSED);
 latest.setHorizontalAlignment(SwingConstants.LEFT);
 headings.setBackground(new Color(0x303030)); headings.setOpaque(true);
 headings.setBorder(createEmptyBorder(0,7,0,18));
 accessible(order,"Sort local replays");
 order.addActionListener(event->change(-page));
 bufferSeconds(0,null);
 downloads.setSelectedIcon(DOWNLOADED);
 style(downloads,"selectedBackground: #40392c");
 downloads.setBorder(createEmptyBorder());
 downloads.addActionListener(event->change(-page));
 thumbnails.setRepeats(false);
 describe(previews,"Show replay thumbnails");
 describe(compact,"Compact table");
 for(var button:List.of(compact,previews)){
   button.setBorder(createEmptyBorder()); button.setContentAreaFilled(false);
   style(button,"selectedBackground: #463b29; selectedForeground: #efbc61");
   button.addItemListener(e->button.setContentAreaFilled(button.isSelected()));
   button.addActionListener(e->{ (button==compact?previews:compact).setSelected(false); localChanged();});
 }
 importButton.setIcon(PLUS);
 var bar=Box.createHorizontalBox();
 for(var c:List.of(order,buffer,importButton,search,sortDownloads,previews,compact,manage,join,find,clear,refresh,downloads)){
   int width=c==compact||c==order||c==importButton||c==search||c==manage||c==join?Short.MAX_VALUE:c==buffer?54:30;
   toolbarSize(c,width);
   bar.add(c);
 }
 var controls=Box.createVerticalBox();
 controls.add(rooms); controls.add(bar);
 filters.add(controls);
 rooms.setVisible(false); rooms.setFont(FONT);
 accessible(rooms,"My groups");
 rooms.addActionListener(e->{
   if(!rooms.isEnabled()) return;
   Object choice=rooms.getSelectedItem();
   if(choice instanceof Group){
     if(choice!=this.group){ selectRoom((Group)choice); localChanged();}
   } else {
     rooms.setSelectedItem(this.group);
     enter("+ Create group".equals(choice));
   }
 });
 add(filters,NORTH);
 var stack=new JPanel(new BorderLayout()){
   @Override public Dimension getPreferredSize(){ return new Dimension(0,super.getPreferredSize().height);}
 };
 stack.setBackground(ColorScheme.DARKER_GRAY_COLOR);
 stack.add(column(settings,rows,0),NORTH);
 var scroll=new JScrollPane(stack,JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
 scroll.setBorder(null);
 scroll.getVerticalScrollBar().setUnitIncrement(ROW_HEIGHT);
 scroll.getViewport().addChangeListener(e->schedule());
 add(column(headings,scroll,0));
 var pages=pair(number,next);
 pages.add(prev,WEST);
 var footer=column(capture,pair(status,pages),4);
 String url="https://ko-fi.com/dextiz";
 var support=button("Support HC Kill Cam on Ko-fi",()->LinkBrowser.browse(url));
 support.setIcon(new ImageIcon(loadImageResource(getClass(),"support.png")));
 support.setFont(FontManager.getDefaultFont().deriveFont(13f));
 support.setForeground(GOLD); support.setContentAreaFilled(false);
 support.setBorder(createCompoundBorder(createMatteBorder(1,0,0,0,new Color(0x494949)),createEmptyBorder(6,0,1,0)));
 support.setCursor(HAND);
 support.setToolTipText("Opens "+url+" in your browser. HC Kill Cam is free.");
 footer.add(support,SOUTH);
 add(footer,SOUTH);
 older.setRepeats(false);
 search.getDocument().addDocumentListener(new DocumentListener(){
   public void changedUpdate(DocumentEvent e){ change(-page);}
   public void insertUpdate(DocumentEvent e){ changedUpdate(e);}
   public void removeUpdate(DocumentEvent e){ changedUpdate(e);}
 });
}

private void searching(boolean on){
 search.setVisible(on);
 if(!on&&!search.getText().isEmpty()) search.setText("");
 else change(-page);
 if(on) search.requestFocusInWindow();
}

static int bufferValue(Integer seconds){ return seconds!=null&&Arrays.binarySearch(TIMES,seconds)>=0?seconds:0;}

void bufferSeconds(int seconds,IntConsumer save){
 saveBuffer=save;
 buffer.setEnabled(save!=null);
 buffer.setText(LABELS[Arrays.binarySearch(TIMES,seconds)]);
 buffer.setForeground(seconds>0?GOLD:Color.LIGHT_GRAY);
}

private void menu(boolean history){
 var button=history?buffer:sortDownloads;
 var labels=history?LABELS:SORTS;
 var save=saveBuffer;
 var menu=new JPopupMenu();
 for(int i=0;i<labels.length;i++){
   int index=i;
   var item=menu.add(labels[i]);
   if(history?labels[i].equals(buffer.getText()):i==fileOrder) item.setForeground(GOLD);
   item.addActionListener(e->{
     if(!history){ fileOrder=index; change(-page);}
     else if(save==saveBuffer){ bufferSeconds(TIMES[index],save); save.accept(TIMES[index]);}
   });
 }
 menu.show(button,0,button.getHeight());
}

private static JToggleButton toggle(String path,int size){
 var image=loadImageResource(FontManager.class,"/net/runelite/client/plugins/"+path);
 return new JToggleButton(new ImageIcon(resizeImage(image,size,size)));
}

private static JButton tool(Icon icon,String hint,Runnable action){
 var b=button("",action);
 b.setIcon(icon); b.setBorder(createEmptyBorder());
 b.setContentAreaFilled(false);
 preferred(b,23,26);
 describe(b,hint);
 return b;
}

private JButton rank(Order by,Icon icon){
 var b=tool(icon,by.toString(),()->{
   if(sort!=by){ sort=by; refreshArchive();}
 });
 if(icon==null) b.setText(by==Order.NEWEST?"Newest":"GP");
 preferred(b,40,29);
 b.setCursor(HAND);
 return b;
}

private static JPanel column(Component top,Component body,int gap){
 var p=new JPanel(new BorderLayout(0,gap));
 p.add(top,NORTH); p.add(body);
 return p;
}

private static JPanel pair(Component main,Component right){
 var p=new JPanel(new BorderLayout(4,3));
 p.setOpaque(false); p.add(main);
 p.add(right,EAST);
 return p;
}

private static JPanel line(Component... cells){
 var p=new JPanel(new GridLayout(1,0,3,0));
 for(var c:cells) p.add(c);
 return p;
}

private void status(String message){ status.setText(message);}

private static void toolbarSize(Component c,int width){
 c.setMaximumSize(new Dimension(width,28));
 preferred(c,min(110,width),28);
}

private static void preferred(Component c,int width,int height){ c.setPreferredSize(new Dimension(width,height));}

private static void style(JComponent c,String css){ c.putClientProperty("FlatLaf.style",css);}

private static void accessible(JComponent c,String title){ c.getAccessibleContext().setAccessibleName(title);}

private static void describe(AbstractButton button,String title){
 button.setToolTipText(title);
 accessible(button,title);
}

private static JButton button(String label,Runnable task){
 var b=new JButton(label);
 b.setMargin(new Insets(3,5,3,5));
 b.addActionListener(event->task.run());
 return b;
}

void offerModes(Runnable share,Runnable view){
 modes=line(button("Sharing",share),button("Viewer only",()->{
   if(SharingNotice.Prompt.viewerOnly().show(this,"Viewer only")) view.run();
 }));
 filters.add(modes,SOUTH);
}

@Override public void onActivate(){
 active=true;
 refresh();
}
@Override public void onDeactivate(){ active=false; older.stop(); generation++; schedule();}
void close(){ closed=true; onDeactivate(); io.shutdown();}
void playbackUnavailable(){ status("Playback unavailable");}
void ownDeathSaved(){ if(active) reload();}

private<T>CompletableFuture<T>submit(Callable<T>work){
 var future=new CompletableFuture<T>();
 try{
   io.execute(()->{
     try{
       T value=work.call();
       SwingUtilities.invokeLater(()->future.complete(value));
     } catch(Exception failure){
       SwingUtilities.invokeLater(()->future.completeExceptionally(failure));
     }
   });
 } catch(RejectedExecutionException full){
   future.completeExceptionally(full);
 }
 return future;
}

private void reload(){
 submit(()->store.list(System.currentTimeMillis())).whenComplete((entries,error)->{
   if(closed) return;
   if(error!=null){ status("Cannot list saved replays"); return;}
   saved.clear();
   for(Entry e:entries) saved.put(e.id,e);
   localChanged();
 });
}

void viewed(UUID id){
 if(id==null) return;
 seen.add(id);
 submit(()->{ store.mark(id,".seen",true); return null;});
 localChanged();
}

void received(Death d){
 if(d.remote&&engine.inbox.allowed(d,d.filterTotal)){
   submit(()->store.save(d)).thenAccept(e->{
     var old=saved.put(e.id,e);
     if(old!=null){
       e.star=old.star; e.seen=old.seen;
     }
     localChanged();
   });
 }
}

private void refresh(){
 if(groups.isSelected()){ version=-1; pages.clear();}
 refreshArchive();
 reload();
}

void refreshArchive(){
 if(account!=engine.account()) stills.clear();
 generation++;
 older.stop();
 archive.clear(); requested.clear();
 cursor=null;
 account=engine.account();
 page=0;
 loading=failed=false;
 rows.scrollRectToVisible(new Rectangle(0,0,1,1));
 if(active&&engine.archive()!=null) fetch();
 localChanged();
}

private boolean stale(int request,ReplayArchiveClient source){
 return request!=generation||account!=engine.account()||source!=engine.archive();
}

private void fetch(){
 var source=engine.archive();
 if(source==null||loading) return;
 loading=true;
 int request=generation;
 source.listing(sort,cursor).thenCompose(batch->{
   var checks=new ArrayList<CompletableFuture<Boolean>>();
   for(var e:batch.entries) checks.add(engine.acceptsDeath(e));
   return CompletableFuture.allOf(checks.toArray(new CompletableFuture<?>[0])).thenApply(done->{
     var passed=new ArrayList<ReplayArchiveClient.Entry>();
     for(int i=0; i<checks.size(); i++) if(checks.get(i).join()) passed.add(batch.entries.get(i));
     return new ReplayArchiveClient.Page(passed,batch.next);
   });
 }).whenCompleteAsync((batch,error)->{
   if(stale(request,source)) return;
   loading=false;
   failed=error!=null;
   cursor=failed?null:batch.next;
   if(!failed) for(var e:batch.entries) archive.put(e.id,e);
   localChanged();
 },SwingUtilities::invokeLater);
}

private void movePage(int step){
 if(!groups.isSelected()) change(step);
 else if(!busy&&group!=null){
   if(step>0) pages.push(last); else pages.pop();
   groupCommand(group,pages.isEmpty()?"state":"state "+pages.peek(),"");
 }
}

private void change(int step){
 page=max(0,page+step);
 localChanged();
 rows.scrollRectToVisible(new Rectangle(0,0,1,1));
}

void localChanged(){
 if(!active||closed) return;
 if(account!=engine.account()){ refreshArchive(); return;}
 if(previews.isSelected()&&restored!=account){
   long owner=restored=account;
   restoring=true;
   submit(store::readPreviews).whenComplete((images,error)->{
     if(closed||owner!=account) return;
     restoring=false;
     if(error!=null||owner!=engine.account()) return;
     images.forEach((id,image)->{ if(!engine.inbox.removed(id)) stills.put(id,new ImageIcon(image));});
     pictures.forEach((item,label)->label.setIcon(stills.get(item.id)));
   });
 }
 older.stop();
 boolean online=engine.archive()!=null,shared=recent.isSelected(),starred=stars.isSelected();
 boolean mine=local.isSelected(),files=mine&&downloads.isSelected(),grouped=groups.isSelected(),bar=!search.isVisible()&&!grouped;
 if(modes!=null) modes.setVisible(!online);
 headings.setVisible(shared);
 for(var b:List.of(latest,levels,gold)){
   boolean selected=b==(sort==Order.NEWEST?latest:sort==Order.TOTAL?levels:gold);
   b.setBorder(createMatteBorder(0,0,2,0,selected?GOLD:headings.getBackground()));
   b.setForeground(selected?GOLD:Color.LIGHT_GRAY);
 }
 compact.setVisible(bar&&shared);
 previews.setVisible(!grouped);
 if(!grouped) rooms.setVisible(false);
 manage.setVisible(grouped);
 if(!grouped) join.setVisible(false);
 previews.setText(bar&&shared?"Previews":"");
 toolbarSize(previews,bar&&shared?88:30);
 order.setVisible(bar&&!shared&&!files);
 buffer.setVisible(bar&&mine&&!files);
 capture.setVisible(mine&&!files);
 importButton.setVisible(bar&&files);
 importButton.setEnabled(engine.codes()!=null);
 sortDownloads.setVisible(bar&&files);
 sortDownloads.setToolTipText("Sort downloads · "+order.getItemAt(fileOrder));
 find.setVisible(bar);
 clear.setVisible(search.isVisible());
 refresh.setVisible(bar && shared || grouped);
 if(!grouped) refresh.setEnabled(true);
 downloads.setVisible(bar&&mine); downloads.setContentAreaFilled(files);
 describe(downloads,files?"Back to my replays":"Local Downloads");
 if(grouped){ showGroup(); return;}
 settings.removeAll();
 int by=shared?0:files?fileOrder:order.getSelectedIndex();
 boolean ranked=shared&&online&&sort!=Order.NEWEST;
 String query=RecentDeaths.playerKey(search.getText());
 var all=new LinkedHashMap<UUID,Identity>();
 long now=System.currentTimeMillis();
 for(Entry e:saved.values()){
   if(starred?!e.star:mine?e.remote:!e.remote||e.receivedAt+ReplayNames.WEEK_MS<=now) continue;
   if(mine&&downloads.isSelected()!=(e.delivery==IMPORTED)) continue;
   if(!e.remote||engine.inbox.allowed(e,e.total)) all.put(e.id,e);
 }
 if(!starred&&!files) for(Death d:engine.visibleDeaths())
   if(shared?d.delivery!=UNCONFIRMED&&d.delivery!=LOCAL:!d.remote) all.putIfAbsent(d.id,d);
 var list=new ArrayList<Identity>();
 if(shared) for(var e:archive.values()){
   if(e.expiresAt()<=now||!engine.inbox.allowed(e,e.total)) continue;
   var item=all.putIfAbsent(e.id,e);
   if(ranked) list.add(item==null?e:item);
 }
 if(!ranked) list.addAll(all.values());
 list.removeIf(e->engine.inbox.removed(e.id)||!e.player.contains(query));
 if(!ranked){
   var compare=Comparator.comparingLong((Identity e)->e.receivedAt);
   if(shared&&sort!=Order.NEWEST) compare=Comparator.comparingLong(this::rankValue).thenComparing(compare);
   else if(by>0) compare=Comparator.comparingLong((Identity e)->metric(e,by)).thenComparing(compare);
   list.sort(compare.reversed());
 }
 var pairs=new HashMap<UUID,Identity>();
 if(shared||starred){
   var victims=new HashMap<String,Identity>();
   for(var e:list) if(!e.pk&&e.kind==ReplayDetails.HCW&&publicView(e)) victims.put(e.player,e);
   list.removeIf(e->{
     var victim=victims.get(e.player);
     if(!e.pk||victim==null||!publicView(e)||!Pair.possible(victim,e)) return false;
     if(victim instanceof Death&&e instanceof Death&&!Pair.matches((Death)victim,(Death)e)) return false;
     return pairs.putIfAbsent(victim.id,e)==null;
   });
 }
 int count=list.size();
 boolean more=shared &&(cursor!=null || loading);
 if(!more) page=min(page,(count-1)/SIZE);
 int end=(page+1)*SIZE;
 if(more&&count<=end&&!loading) older.restart();
 pictures.clear();
 rows.removeAll();
 for(int i=page*SIZE; i<min(count,end); i++) row(list.get(i),by,pairs.get(list.get(i).id),null);
 String suffix=more?"+":"";
 prev.setEnabled(page>0);
 next.setEnabled(count>end);
 number.setText((page+1)+" / "+max(1,(count+SIZE-1)/SIZE)+suffix);
 number.setToolTipText(count+suffix+" replays");
 boolean sending=shared&&engine.captureEpoch().sharing();
 status.setIcon(sending?CLOUD:shared||starred?null:LOCK);
 status.setForeground(sending?GOLD:Color.LIGHT_GRAY);
 if(shared&&failed) status("Archive unavailable");
 else if(count>0) status(shared?engine.uploadMode():starred?"Starred":files?"Downloads":"Local");
 else if(more) status(query.isEmpty()?"Loading...":"Searching...");
 else status(!query.isEmpty()?"No matches":starred?"No starred replays":shared?"No deaths yet":"No replays yet");
 refreshRows();
}

private void refreshRows(){
 rows.revalidate(); rows.repaint();
 schedule();
}

private Group selected(){
 var root=engine.group;
 return root!=null&&root.ready&&group!=null&&group.rooms==root.rooms?group:null;
}

private void selectRoom(Group room){
 settings.removeAll();
 group=room; version=-1;
 state=new String[0][];
 busy=false; pages.clear();
}

private void showGroup(){
 var root=engine.group;
 if(root==null||!root.ready){ selectRoom(null); rooms.setVisible(false);}
 else {
   var joinedRooms=root.rooms.stream().filter(Group::joined).toArray();
   if(selected()==null || !busy && !group.joined() && (state.length>0 || joinedRooms.length>0))
     selectRoom(joinedRooms.length==0?root:(Group)joinedRooms[0]);
   rooms.setEnabled(false);
   if(!Arrays.equals(choices,joinedRooms)){
     choices=joinedRooms;
     rooms.setModel(new DefaultComboBoxModel<>(choices));
     rooms.addItem("+ Join group"); rooms.addItem("+ Create group");
   }
   rooms.setSelectedItem(group); rooms.setVisible(joinedRooms.length>0);
   rooms.setEnabled(!busy);
 }
 if(group!=null&&group.joined()&&!busy&&group.version!=version&&pages.isEmpty()) groupCommand(group,"state","");
 boolean joined=state.length>0;
 if(!joined) settings.removeAll();
 manage.setText(!joined?"Create group":settings.getComponentCount()==0?"Group settings":"Hide settings");
 manage.setEnabled(!busy && group!=null && (joined || !group.joined()));
 join.setEnabled(manage.isEnabled()); join.setVisible(!joined);
 refresh.setEnabled(!busy);
 pictures.clear();
 rows.removeAll();
 int count=0;
 for(var r:state) if(r.length==6){
   last=r[1];
   row(new Identity(group.id(last),Long.parseLong(r[3]),false,r[2],parseInt(r[4])>>1,0),0,null,last);
   count++;
 }
 if(count==0) rows.add(info(group==null?"Log in to use groups":busy?"Loading...":joined?"No replays yet":"Private group replays",LOCK));
 prev.setEnabled(!busy&&!pages.isEmpty());
 next.setEnabled(!busy&&count>=SIZE&&!"1".equals(last));
 number.setText(""+(pages.size()+1));
 status.setIcon(LOCK);
 status(busy?"Loading...":joined?state[0][0]:group!=null&&group.joined()?"Group unavailable":"Group");
 refreshRows();
}

private void groupCommand(Group g,String command,String body){ groupCommand(g,command,body,null);}

private void groupCommand(Group g,String command,String body,String nextCommand){
 if(closed) return;
 if(busy||g!=selected()){
   status("Group changed - try again");
   return;
 }
 busy=true; version=g.version;
 rooms.setEnabled(false);
 manage.setEnabled(false);
 join.setEnabled(false);
 submit(()->{
   var result=g.command(command,body);
   return nextCommand==null?result:g.command(nextCommand,"");
 }).whenComplete((data,error)->{
   if(closed||g!=group) return;
   busy=false;
   if(g!=selected()) return;
   var previous=state;
   state=error==null?data:new String[0][];
   boolean invite=command.equals("create")||command.equals("rotate")||command.startsWith("remove ");
   if(settings.getComponentCount()>0 && (state.length==0 || !Arrays.equals(previous[0],state[0])
      ||!Arrays.deepEquals(members(previous),members(state)))) settings.removeAll();
   version=g.version;
   if(!command.startsWith("state ")||state.length==0) pages.clear();
   localChanged();
   if(!groups.isSelected()) return;
   if(error!=null) status(g.joined()?"Group unavailable":"Join or create failed");
   else if(invite&&state.length>0) expand(2);
 });
}

private boolean memberOf(Group g,Object member){ return g==selected()&&member==g.membership;}

private void playGroup(Group g,String seq,Object member){
 status("Downloading...");
 submit(()->{
   synchronized(g){ return !closed&&memberOf(g,member)?g.download(seq):null;}
 }).whenComplete((e,error)->{
   if(closed||!memberOf(g,member)) return;
   if(error!=null){ status("Download failed"); return;}
   saved.put(e.id,e);
   localChanged();
   engine.playFavorite(store,e);
 });
}

private static final String GROUP_NAME="[A-Za-z0-9 _-]{1,28}";

private void enter(boolean create){
 var g=group;
 String input=showInputDialog(this,create?"Private group name (1-28 letters, numbers, spaces, _ or -)":"Group invite code");
 if(input==null||input.isBlank()) return;
 input=input.strip();
 if(!create) input=input.toUpperCase(Locale.ROOT);
 if(!create&&input.matches("HCG-?[A-Z2-9]{4}-?[A-Z2-9]{4}"))
   input=input.replaceFirst("HCG-?([A-Z2-9]{4})-?","HCG-$1-");
 if(!input.matches(create?GROUP_NAME:"HCG-(?:[A-Z2-9]{4}-[A-Z2-9]{4}|[A-Z2-9]{12}-[A-Z2-9]{16})")){
   status(create?"Invalid group name":"Invalid group code");
   return;
 }
 if(g!=null&&showConfirmDialog(this,text("group"),create?"Create group":"Join group",OK_CANCEL_OPTION)==0&&g==selected()){
   selectRoom(g.vacant());
   groupCommand(group,create?"create":"join "+input,create?input:"");
 }
}

private static String[] members(String[][] rows){
 return Arrays.stream(rows).filter(r->r.length==3).map(r->r[2]).toArray(String[]::new);
}

private void collapse(){
 settings.removeAll();
 manage.setText("Group settings");
 settings.revalidate(); settings.repaint();
}

private static JLabel gold(String title){
 var label=info(title,null);
 label.setForeground(GOLD); label.setFont(FontManager.getRunescapeBoldFont());
 return label;
}

private static JPanel settingsPage(){
 var p=new JPanel(new BorderLayout(0,8));
 p.setBorder(createEmptyBorder(6,3,4,3));
 return p;
}

private void groupSettings(){
 if(state.length==0) enter(true);
 else if(settings.getComponentCount()>0) collapse();
 else expand(state[0][2].equals("1")?0:1);
}

private void expand(int section){
 settings.removeAll();
 manage.setText("Hide settings");
 var g=group;
 var h=state[0];
 boolean owner=h[2].equals("1");
 BooleanSupplier current=()->g==selected()&&!busy&&state.length>0&&Arrays.equals(state[0],h);
 var tabs=new JTabbedPane();
 tabs.setFont(FONT);
 style(tabs,"tabInsets: 2,5,2,5; underlineColor: #efbc61; selectedForeground: #efbc61; selectedBackground: #463b29; tabAlignment: fill");
 int rules=parseInt(h[3]),mine=parseInt(h[6]);
 int[] initial={rules|(parseInt(h[4])<<8)|(parseInt(h[5])<<9),mine|(g.notifications?512:0)};
 int[] draft=initial.clone();
 for(int page=0;page<2;page++){
   boolean personal=page==1;
   int tab=page;
   var box=Box.createVerticalBox();
   JCheckBox left=null;
   String[] names={"Regular","HCW","HCIM","HCGIM","PvM","PvP","Minigames","Other",
       personal?"Pause my uploads":"Pause group uploads",personal?"Notifications":"Lock invites"};
   for(int i=0;i<10;i++){
     if(i%4==0){
       var title=gold(i==0?"Account type":i==4?"Death type":personal?"My controls":"Group controls");
       title.setBorder(createEmptyBorder(i==0?0:7,0,3,0));
       box.add(line(title));
     }
     int bit=1<<i;
     var c=new JCheckBox(names[i],(initial[page]&bit)!=0);
     c.setEnabled(personal?i>=8||(rules&bit)!=0:owner); c.setFont(FONT);
     c.setBorder(createEmptyBorder(4,3,4,2));
     style(c,"icon.selectedBackground: #efbc61; icon.checkmarkColor: #252525");
     c.setOpaque(true);
     Runnable tint=()->c.setBackground(c.isSelected()?UNSEEN:ColorScheme.DARKER_GRAY_COLOR);
     tint.run();
     c.addItemListener(e->{ tint.run(); draft[tab]^=bit;});
     if(i<8&&i%2==0) left=c;
     else {
       box.add(i>=8?line(c):line(left,c)); box.add(Box.createVerticalStrut(3));
     }
   }
   var panel=settingsPage();
   panel.add(box);
   panel.add(info(personal?"Group rules still apply.":"Both filters must match.",null),SOUTH);
   tabs.addTab(personal?"My sharing":"Rules",panel);
 }
 var members=settingsPage();
 var names=new JList<>(members(state));
 if(owner){
   var code=new JTextField(h[1]);
   code.setEditable(false); code.setForeground(GOLD);
   code.setFont(FontManager.getRunescapeBoldFont());
   members.add(pair(code,button("Copy",()->{ code.selectAll(); code.copy();})),NORTH);
 }
 names.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
 names.setVisibleRowCount(6); names.setFixedCellHeight(25);
 members.add(new JScrollPane(names));
 String[] options=owner?new String[]{"New code","Rename","Remove","Close group"}:new String[]{"Leave group"};
 var actions=new JPanel(new GridLayout(0,2,4,4));
 for(String action:options) actions.add(button(action,()->{
   if(!current.getAsBoolean()) return;
   if(!Arrays.equals(draft,initial)&&showConfirmDialog(tabs,"Discard unsaved changes?",
       "Group settings",OK_CANCEL_OPTION)!=0) return;
   collapse();
   memberAction(g,action,names.getSelectedValue());
 }));
 members.add(actions,SOUTH);
 tabs.addTab("Members",members); tabs.setSelectedIndex(section);
 var title=gold("Group settings");
 title.setIcon(LOCK);
 settings.add(pair(title,info(owner?"Owner":"Member",null)),NORTH);
 settings.add(tabs);
 settings.add(line(button("Cancel",this::collapse),button("Save",()->{
   if(!current.getAsBoolean()) return;
   collapse();
   int bits=draft[0];
   if(draft[1]!=initial[1]) g.notifications((draft[1]&512)!=0);
   String personal=draft[1]!=initial[1]?"mine "+(draft[1]&511):null;
   if(owner&&bits!=initial[0]) groupCommand(g,"rules "+(bits&255)+" "+(bits>>8&1)+" "+(bits>>9),"",personal);
   else if(personal!=null) groupCommand(g,personal,"");
 })),SOUTH);
 settings.revalidate(); settings.repaint();
 settings.scrollRectToVisible(new Rectangle(0,0,1,1));
}

private void memberAction(Group g,String action,String member){
 if(action.equals("Rename")){
   String name=showInputDialog(this,"Group name");
   if(name==null) return;
   name=name.strip();
   if(name.matches(GROUP_NAME)) groupCommand(g,"rename",name);
   else status("Invalid group name");
   return;
 }
 boolean remove=action.equals("Remove");
 if(remove && (member==null || g.player.equals(RecentDeaths.playerKey(member)))){
   status("Select another member");
   return;
 }
 if(showConfirmDialog(this,action+(remove?" "+member:"")+"?",
     "Members",OK_CANCEL_OPTION)!=0) return;
 if(remove){
   for(var r:state) if(r.length==3&&r[2].equals(member)) groupCommand(g,"remove "+r[1],"");
 } else groupCommand(g,action.equals("New code")?"rotate":action.equals("Leave group")?"leave":"close","");
}

private long rankValue(Identity item){
 if(item instanceof ReplayArchiveClient.Entry) return ((ReplayArchiveClient.Entry)item).rank(sort);
 if(sort==Order.BANK) return item.bank;
 return item instanceof Entry?((Entry)item).total:((Death)item).filterTotal;
}

private static long metric(Identity e,int by){
 return by==2?e.score.hit:e.pk==(by==1)?e.score.gp:-1;
}

void setBadge(IconID icon,BufferedImage image){
 boolean iron=icon==IconID.HARDCORE_IRONMAN||icon==IconID.HARDCORE_GROUP_IRONMAN;
 badges.put(icon,new ImageIcon(iron?luminanceScale(image,2f):image));
 localChanged();
}

void setSwords(BufferedImage image){
 swords=new ImageIcon(image,"Dual");
 localChanged();
}

void setCoinIcon(BufferedImage image){
 coins=new ImageIcon(resizeImage(image,18,16),"GP");
 gold.setText(""); gold.setIcon(coins);
 localChanged();
}

private static JLabel info(String text,Icon icon){
 var label=new JLabel(text,icon,SwingConstants.LEFT);
 label.setIconTextGap(2); label.setFont(FONT);
 label.setForeground(new Color(0xbdb9b2));
 return label;
}

private static boolean publicView(Identity e){
 return e instanceof Entry?((Entry)e).remote:!(e instanceof Death)||((Death)e).remote;
}

private void schedule(){
 pending.replaceAll((item,wanted)->wanted&&active&&pictures.containsKey(item)
    &&!pictures.get(item).getVisibleRect().isEmpty());
 if(active&&!pictures.isEmpty()&&pending.size()<2) thumbnails.restart();
 else thumbnails.stop();
}

private void preview(){
 if(!active||batching||pending.size()>=2) return;
 var ids=new LinkedHashSet<UUID>();
 for(var entry:pictures.entrySet()){
   var picture=entry.getValue();
   if(picture.getIcon()!=null||pending.containsKey(entry.getKey())||picture.getVisibleRect().isEmpty()) continue;
   if(restoring||!engine.canPreview()){ thumbnails.restart(); return;}
   var item=entry.getKey();
   if(recent.isSelected()&&archive.containsKey(item.id)&&publicView(item)&&requested.add(item.id)) ids.add(item.id);
   else if(ids.isEmpty()) loadPreview(item);
   if(ids.size()==SIZE) break;
   if(pending.size()>=2) return;
 }
 var source=engine.archive();
 if(ids.isEmpty()||source==null) return;
 int request=generation;
 batching=true;
 source.previews(ids).whenCompleteAsync((images,error)->{
   batching=false;
   if(!active||stale(request,source)){ schedule(); return;}
   if(error==null){
     images.keySet().removeIf(engine.inbox::removed);
     requested.removeAll(images.keySet());
     images.forEach(this::remember);
     pictures.forEach((item,label)->{ if(images.containsKey(item.id)) label.setIcon(stills.get(item.id));});
     submit(()->{ images.forEach(store::savePreview); return null;});
   }
   preview();
 },SwingUtilities::invokeLater);
}

private void remember(UUID id,BufferedImage image){
 if(stills.size()>=Library.PREVIEWS) stills.remove(stills.keySet().iterator().next());
 stills.put(id,new ImageIcon(image));
}

private void loadPreview(Identity item){
 var id=item.id;
 var file=saved.get(id);
 var source=engine.archive();
 long owner=account;
 pending.put(item,true);
 BooleanSupplier current=()->Boolean.TRUE.equals(pending.get(item))&&owner==engine.account()&&!engine.inbox.removed(id)&&engine.canPreview();
 var decoded=file==null&&item instanceof ReplayArchiveClient.Entry&&source!=null
    ?source.download((ReplayArchiveClient.Entry)item,()->!current.getAsBoolean(),(p,c,t)->p.preview(id,c))
    :submit(()->{
     if(!current.getAsBoolean()) throw new CancellationException();
     if(item instanceof Death) return ((Death)item).playback();
     if(file==null) throw new CancellationException();
     return file.preview(store);
   });
 var loaded=sceneReady.thenCompose(v->decoded).thenComposeAsync(clip->{
   if(!current.getAsBoolean()) throw new CancellationException();
   return loadScene.apply(clip,current);
 },io);
 sceneReady=loaded.handle((scene,error)->null);
 loaded.thenApplyAsync(scene->{
   if(!current.getAsBoolean()) throw new CancellationException();
   var image=scene.still();
   if(current.getAsBoolean()) store.savePreview(id,image);
   return image;
 },io).whenCompleteAsync((image,error)->{
   boolean visible=current.getAsBoolean();
   pending.remove(item);
   if(!visible){ schedule(); return;}
   if(error==null) remember(id,image);
   pictures.get(item).setIcon(error==null?stills.get(id):PLAY);
   preview();
 },SwingUtilities::invokeLater);
}

private void row(Identity item,int by,Identity other,String seq){
 var id=item.id;
 var e=saved.get(id);
 var pk=other==null?null:saved.get(other.id);
 var death=item instanceof Death ?(Death)item:null;
 boolean watched=seen.contains(id) || e!=null && e.seen || other!=null && seen.contains(other.id) || pk!=null && pk.seen;
 var g=group;
 Object member=seq==null?null:g.membership;
 boolean starred=seq!=null?g.star(seq):e!=null && e.star || pk!=null && pk.star;
 boolean shared=recent.isSelected();
 var name=new JLabel(item.displayName);
 var delivery=e!=null?e.delivery:death==null?null:death.delivery;
 boolean badge=seq!=null?item.kind!=0:delivery!=LOCAL&&delivery!=IMPORTED;
 name.putClientProperty("html.disable",true);
 name.setMinimumSize(new Dimension(0,16));
 name.setForeground(watched?Color.WHITE:new Color(0xffe6af));
 var watch=button("",()->{
   if(seq!=null&&!memberOf(g,member)) return;
   if(seq==null||e!=null) play(item);
   else playGroup(g,seq,member);
 });
 boolean thumb=seq==null&&previews.isSelected(),table=shared&&compact.isSelected();
 var star=tool(starred?SAVED:STAR,(starred?"Unstar ":"Star ")+item.displayName,()->{
   if(seq!=null){ if(memberOf(g,member)) g.star(seq,!starred); localChanged(); return;}
   star(item,!starred);
   if(other!=null) star(other,!starred);
 });
 String timestamp=String.format(Locale.ENGLISH,shared?"%1$tA, %1$td %1$tb %1$tY · %1$tR":"%1$td %1$tb %1$tR",item.receivedAt);
 String type=seq!=null || e!=null && e.remote?"":item.pk?"PK":"Death";
 if(e!=null&&e.edited) type="Clip";
 String detail,amount=null;
 if(shared){
   var meta=archive.get(id);
   int total=meta!=null&&meta.total>0?meta.total:death!=null?death.filterTotal:e!=null?e.total:0;
   long gp=meta!=null&&meta.bank>=0?meta.bank:item.bank;
   detail=total>0?Integer.toString(total):"-";
   amount=gp<0?null:LocalBankValue.bankAmount(gp);
 } else {
   long gp=item.score.gp;
   if(local.isSelected()&&gp>0) amount=(item.pk?"+":"-")+LocalBankValue.amount(gp);
   detail=type.isEmpty()?timestamp:by==2&&item.score.hit>=0?type+" · "+item.score.hit+" hit"
      :amount==null?type+" · "+timestamp.substring(7):type;
 }
 boolean unconfirmed=delivery==UNCONFIRMED;
 var title=Box.createHorizontalBox();
 for(var icon:new Icon[]{badge?badges.get(ReplayChat.BADGES.get(item.kind)):null,
     item.pk||other!=null?badges.get(IconID.SKULL):null,other!=null?swords:null}){
   if(icon==null) continue;
   if(title.getComponentCount()>0) title.add(Box.createHorizontalStrut(2));
   if(icon==swords){
     var open=tool(icon,"Play PK Cam",()->play(other));
     open.setMaximumSize(new Dimension(icon.getIconWidth(),icon.getIconHeight()));
     title.add(open);
   } else title.add(new JLabel(icon));
 }
 if(title.getComponentCount()>0) title.add(Box.createHorizontalStrut(table?2:4));
 title.add(name);
 watch.setLayout(new BorderLayout(table?2:5,0)); watch.setCursor(HAND);
 int pad=thumb?4:7;
 watch.setBorder(createEmptyBorder(pad,0,pad,0));
 watch.setContentAreaFilled(false);
 preferred(watch,0,(table?31:thumb?55:ROW_HEIGHT)-1);
 String action=(watched?"Replay ":"Play ")+item.displayName;
 String mode=!badge?"":item.kind==ReplayDetails.HCIM?"HCIM · ":item.kind==ReplayDetails.HCGIM?"HCGIM · ":"HCW · ";
 action=mode+(other!=null?"Dual · ":item.pk?"PK · ":"")+action;
 accessible(watch,action);
 watch.setToolTipText(action+" · "+timestamp+(shared||e==null||e.remote?"":" · "+e.delivery));
 var actions=new JPanel(new GridLayout(1,0));
 actions.setOpaque(false);
 if(local.isSelected()&&e!=null&&e.extended&&!e.edited)
   actions.add(tool(CLOCK,"Full Replay · Play or edit",()->engine.playFull(store,e)));
 String owner=e!=null&&e.delivery==LOCAL?engine.codeOwner(account,engine.codes()):null;
 if(owner!=null && (e.pk || owner.equals(e.player)))
   actions.add(tool(SHARE,"Share by code",()->shareCode(e)));
 else if(e!=null&&!e.edited&&engine.canShare(e)) actions.add(tool(SHARE,"Share publicly",()->share(e)));
 else if(death!=null&&engine.canRetry(death))
   actions.add(tool(REFRESH,"Retry upload",()->engine.retry(id)));
 actions.add(star);
 preferred(actions,20*actions.getComponentCount(),24);
 if(table){
   var values=line(info(detail,null),info(amount==null?"-":amount,null));
   values.setOpaque(false);
   preferred(values,71,20);
   for(var value:values.getComponents()) ((JLabel)value).setHorizontalAlignment(SwingConstants.RIGHT);
   watch.add(title); watch.add(values,EAST);
 } else {
   var line=Box.createHorizontalBox();
   var label=info(unconfirmed?"Unconfirmed":detail,shared&&!unconfirmed?TOTAL:null);
   line.add(label);
   if(amount!=null&&!unconfirmed){
     if(!detail.isEmpty()) line.add(Box.createHorizontalStrut(shared?max(3,(thumb?45:56)-label.getPreferredSize().width):4));
     var value=info(coins==null?amount+" gp":amount,coins);
     if(!shared) value.setForeground(item.pk?new Color(0x64d987):new Color(0xff7777));
     line.add(value);
   }
   var play=new JLabel(watched?"Replay":"▶ Play",SwingConstants.CENTER){
     @Override protected void paintComponent(Graphics g){
       var fill=(Graphics2D)g.create();
       fill.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
       fill.setColor(watched?new Color(0x383838):GOLD);
       int arc=watched?16:6;
       fill.fillRoundRect(0,(getHeight()-22)/2,getWidth(),22,arc,arc);
       fill.dispose();
       super.paintComponent(g);
     }
   };
   play.setFont(FONT);
   play.setForeground(watched?new Color(0xd0d0d0):new Color(0x23180d));
   preferred(play,48,22);
   var details=new JPanel(new GridLayout(2,1));
   details.setOpaque(false);
   watch.add(details);
   if(thumb){
     var picture=new JLabel(stills.get(id),SwingConstants.CENTER){
       @Override public Dimension getPreferredSize(){
         return new Dimension(max(32,min(52,watch.getWidth()-max(154,details.getPreferredSize().width)-5)),34);
       }
     };
     pictures.put(item,picture);
     watch.add(picture,WEST);
     details.add(pair(title,actions)); details.add(pair(line,play));
   } else {
     details.add(title); details.add(line);
     watch.add(play,EAST);
   }
 }
 JPanel box;
 if(thumb&&!table){ box=new JPanel(new BorderLayout()); box.add(watch);}
 else box=pair(watch,actions);
 box.setOpaque(true);
 box.setBackground(watched?ColorScheme.DARKER_GRAY_COLOR:UNSEEN);
 box.setBorder(createCompoundBorder(createMatteBorder(0,0,1,0,new Color(watched?0x303134:0x493d2d)),
     createCompoundBorder(createMatteBorder(0,watched?0:2,0,0,GOLD),createEmptyBorder(0,(table?4:6)-(watched?0:2),0,thumb?4:0))));
 if(local.isSelected()&&e!=null&&!e.remote){
   var menu=new JPopupMenu();
   menu.add("Delete").addActionListener(event->delete(e,timestamp));
   watch.setComponentPopupMenu(menu);
   for(var c:actions.getComponents()) ((JComponent)c).setComponentPopupMenu(menu);
 }
 rows.add(box);
}

private static final java.util.regex.Pattern CODE=java.util.regex.Pattern.compile("(?i)\\bHCKC-[A-Z2-9]{4}(?:-?|[A-Z2-9]{2})[A-Z2-9]{4}\\b");

static String code(String text){
 var matcher=CODE.matcher(DeathBroadcast.stripTags(text));
 if(!matcher.find()) return null;
 String key=matcher.group().replaceFirst("(.{9})-","$1").toUpperCase(Locale.ROOT);
 return matcher.find()?null:key;
}

private final class Codes implements BooleanSupplier{
 final Group profile=engine.group;
 final ReplayArchiveClient server=engine.codes();
 final long version=engine.account();
 String owner(){
   String owner=engine.codeOwner(version,server);
   return !closed&&profile==engine.group?owner:null;
 }
 public boolean getAsBoolean(){ return owner()!=null;}
}

private void shareCode(Entry e){
 var codes=new Codes();
 String owner=codes.owner();
 if(owner==null||e.delivery!=LOCAL) return;
 submit(()->store.decode(e,false,true,true).clip).whenComplete((clip,error)->{
   if(!codes.getAsBoolean()) return;
   if(error!=null){ status("Cannot open replay"); return;}
   if(!owner.equals(RecentDeaths.playerKey(clip.name))){
     status("Log in as "+clip.name+" to share");
     return;
   }
   if(showConfirmDialog(this,text("code"),e.edited?"Share edited replay by code":"Share by code",OK_CANCEL_OPTION,
       WARNING_MESSAGE)!=OK_OPTION||!codes.getAsBoolean()) return;
   status("Sharing...");
   submit(()->code(new String(codes.server.share(store,e,clip,codes),US_ASCII))).whenComplete((key,failure)->{
     if(!codes.getAsBoolean()) return;
     if(key==null){ status("Share failed"); return;}
     status("Shared by code");
     var field=new JTextField(key.replaceFirst("^(.{9})(.{4})$","$1-$2"));
     field.setEditable(false); field.selectAll();
     try{ field.copy();} catch(IllegalStateException|SecurityException ignored){}
     showMessageDialog(this,field,"Replay code",PLAIN_MESSAGE);
   });
 });
}

void importCode(String text){
 var codes=new Codes();
 if(text==null||codes.server==null||closed) return;
 if(!codes.getAsBoolean()){ status("Log in to import"); return;}
 String key=code(text.strip());
 if(key==null){ status("Invalid replay code"); return;}
 UUID id=UUID.nameUUIDFromBytes(key.getBytes(US_ASCII));
 status("Opening replay...");
 submit(()->{
   var savedImport=store.find(id);
   if(savedImport!=null) return savedImport;
   if(!codes.getAsBoolean()) return null;
   return codes.server.importCode(store,id,key,codes);
 }).whenComplete((entry,error)->{
   if(!codes.getAsBoolean()) return;
   if(error!=null||entry==null){
     status("Import failed");
     showMessageDialog(this,"Could not import this replay.","Import Replay",WARNING_MESSAGE);
     return;
   }
   saved.put(id,entry);
   local.setSelected(true);
   downloads.setSelected(true);
   searching(false);
   engine.playFavorite(store,entry);
 });
}

private void share(Entry e){
 var offer=engine.offerShare(e);
 if(offer==null) return;
 String notice=text("public")+text(offer.sharingEnabled?"camera":"private")
     +(offer.sharingEnabled&&!e.pk?"Includes recorded bank value if available.":"")
     +text("retention")+(offer.sharingEnabled?"":text("later"));
 offer.answer(showOptionDialog(this,notice,"Share replay for "+e.displayName+"?",
     DEFAULT_OPTION,WARNING_MESSAGE,null,new String[]{"Share","Cancel"},"Cancel")==0);
 localChanged();
}

private void capture(){
 if(engine.bufferSeconds==0){ searching(false); menu(true); return;}
 capture.setEnabled(false); capture.setText("Saving...");
 long owner=account;
 submit(()->{
   var entry=owner==engine.account()?engine.history.snapshot(store,engine.bufferSeconds).get():null;
   if(entry==null) return null;
   try{
     var ext=new Extended(store,entry,true,null);
     return ext.save(0,ext.length);
   } finally{ store.delete(entry.id);}
 }).whenComplete((e,error)->{
   capture.setEnabled(true); capture.setText("Save buffer");
   if(e!=null){ saved.put(e.id,e); change(-page);}
   status(error!=null?"Save failed":e==null?"Buffer empty":"Saved");
 });
}

private void delete(Entry e,String time){
 Object[] options={"Cancel","Delete forever"};
 if(showOptionDialog(this,"Delete "+e.displayName+" · "+time+" from this device?\n"
     +"Permanent. Shared copies are unaffected.","Delete replay",DEFAULT_OPTION,
     WARNING_MESSAGE,null,options,options[0])!=1||closed) return;
 var id=e.id;
 pending.keySet().removeIf(item->item.id.equals(id));
 submit(()->{ store.delete(id); engine.recent.forget(id); engine.inbox.dismiss(id); return null;}).whenComplete((v,error)->{
   if(closed) return;
   if(error!=null){ status("Could not delete replay"); return;}
   saved.remove(id);
   seen.remove(id);
   stills.remove(id);
   localChanged();
 });
}

private void play(Identity item){
 var file=saved.get(item.id);
 if(file!=null) engine.playFavorite(store,file);
 else if(item instanceof Death) engine.playHistoryDeath((Death)item);
 else download(item.id,false);
}

private void star(Identity item,boolean on){
 var id=item.id;
 boolean save=on&&!saved.containsKey(id);
 if(save&&!(item instanceof Death)){ download(id,true); return;}
 submit(()->{
   if(save) store.save((Death)item);
   store.mark(id,".star",on);
   return store.find(id);
 }).whenComplete((entry,error)->{
   if(closed) return;
   if(error!=null || on && entry==null){ status("Cannot save replay"); return;}
   if(entry==null) saved.remove(id);
   else saved.put(id,entry);
   localChanged();
 });
}

private void download(UUID id,boolean star){
 var e=archive.get(id);
 var source=engine.archive();
 if(source==null||e==null) return;
 int request=generation;
 status("Downloading...");
 source.download(e,engine::lowOnMemory).whenCompleteAsync((d,error)->{
   if(stale(request,source)) return;
   if(error!=null){ status("Download failed"); return;}
   if(!engine.inbox.allowed(d,d.filterTotal)) return;
   e.select(d);
   if(star) star(d,true);
   else { received(d); engine.playHistoryDeath(d);}
 },SwingUtilities::invokeLater);
}

void findPerspective(Engine.ArchiveLookup lookup){
 Entry other=null;
 for(var e:saved.values()){
   if(!e.remote||engine.inbox.removed(e.id)||!Pair.possible(lookup.base,e)) continue;
   if(other!=null) return;
   other=e;
 }
 if(other!=null){
   Entry candidate=other;
   submit(()->lookup.current()?candidate.replay(store):null).thenAccept(d->{
     if(d!=null&&lookup.current()) lookup.found(d);
   });
 } else {
   var selected=archive.get(lookup.base.id);
   if(selected!=null) selected.select(lookup.base);
   lookup.searchArchive();
 }
}
}
