package se.sandr.killcam;

import java.awt.*;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.*;
import javax.swing.*;
import javax.swing.event.*;
import net.runelite.client.ui.*;
import net.runelite.client.ui.components.IconTextField;
import net.runelite.client.util.ImageUtil;
import static java.awt.BorderLayout.*;
import static javax.swing.BorderFactory.*;
import static se.sandr.killcam.SharingNotice.text;
import se.sandr.killcam.FavoriteReplays.Entry;
import se.sandr.killcam.RecentDeaths.*;
import static se.sandr.killcam.RecentDeaths.Delivery.UNCONFIRMED;
import se.sandr.killcam.ReplayArchiveClient.Order;

final class ReplayHistoryPanel extends PluginPanel{
 private final ReplayEngine engine;
 private final FavoriteReplays store;
 private final ThreadPoolExecutor io=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,
     new ArrayBlockingQueue<>(32),ReplayEngine.daemon("hcw-history"));
 private final Map<UUID,Entry>saved=new HashMap<>();
 private final Set<UUID>seen=new HashSet<>();
 private final Map<UUID,ReplayArchiveClient.Entry>archive=new LinkedHashMap<>();
 private ReplayArchiveClient.Entry cursor;
 private static final Color GOLD=new Color(0xe9bb64),UNSEEN=new Color(0x443923);
 private final JPanel rows=new JPanel(),filters=new JPanel(new BorderLayout(0,4)),sorting;
 private final JToggleButton recent=new JToggleButton("Recent Deaths",true),
     local=new JToggleButton("Local Deaths"),stars=new JToggleButton("★");
 private final JTextField search=new JTextField(1);
 private final JComboBox<Order>sort=new JComboBox<>(Order.values());
 private final JLabel status=new JLabel(),mode=new JLabel(),number=new JLabel();
 private final javax.swing.Timer older=new javax.swing.Timer(240,e -> fetch());
 private final JButton prev=button("Prev page",() -> change(-1));
 private final JButton next=button("Next page",() -> change(1));
 private JPanel modes;
 private int page,generation;
 private long account;
 private boolean active,loading,closed,failed;
 private static final int SIZE=ReplayArchiveClient.PAGE_SIZE;

 ReplayHistoryPanel(ReplayEngine engine,FavoriteReplays store){
   super(false);
   this.engine=engine;
   this.store=store;
   setLayout(new BorderLayout(0,6));
   setBorder(createEmptyBorder(8,8,8,8));
   setBackground(ColorScheme.DARK_GRAY_COLOR);
   var header=new JPanel(new BorderLayout(0,5));
   mode.setForeground(GOLD);
   header.add(pair(new JLabel("Death replays"),mode),NORTH);
   var group=new ButtonGroup();
   for(var tab : List.of(recent,local,stars)){
     group.add(tab);
     tab.setMargin(new Insets(4,2,4,2));
     tab.addActionListener(event -> change(-page));
   }
   boolean compact=recent.getPreferredSize().width>96;
   if(compact){
     recent.setText("Recent");
     local.setText("Local");
   }
   stars.setMargin(new Insets(4,4,4,4));
   stars.setForeground(GOLD);
   describe(stars,"Starred replays");
   header.add(compact ? pair(line(recent,local),stars) : pair(recent,pair(local,stars)));
   String hint="Search by player name";
   search.getAccessibleContext().setAccessibleName(hint);
   search.setToolTipText(hint+" (Esc to clear)");
   search.setMargin(new Insets(5,6,5,4));
   search.putClientProperty("JTextField.placeholderText",hint);
   search.putClientProperty("JTextField.leadingIcon",new ImageIcon(
       ImageUtil.loadImageResource(IconTextField.class,IconTextField.Icon.SEARCH.getFile())));
   search.putClientProperty("JTextField.showClearButton",true);
   search.getInputMap().put(KeyStroke.getKeyStroke("ESCAPE"),"clear");
   search.getActionMap().put("clear",new AbstractAction(){
     public void actionPerformed(java.awt.event.ActionEvent event){ search.setText(""); }
   });
   sort.getAccessibleContext().setAccessibleName("Sort shared replays");
   sort.addActionListener(event -> refreshArchive());
   filters.add(search,NORTH);
   sorting=pair(sort,button("Refresh",this::refresh));
   filters.add(sorting);
   header.add(filters,SOUTH);
   add(header,NORTH);
   rows.setLayout(new BoxLayout(rows,BoxLayout.Y_AXIS));
   var stack=new JPanel(new BorderLayout()){
     @Override public Dimension getPreferredSize(){ return new Dimension(0,super.getPreferredSize().height); }
   };
   stack.setBackground(ColorScheme.DARKER_GRAY_COLOR);
   stack.add(rows,NORTH);
   var scroll=new JScrollPane(stack,JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
   scroll.setBorder(null);
   scroll.getVerticalScrollBar().setUnitIncrement(42);
   add(scroll);
   var footer=new JPanel(new BorderLayout(0,4));
   footer.add(line(prev,next));
   footer.add(pair(status,number),SOUTH);
   add(footer,SOUTH);
   older.setRepeats(false);
   search.getDocument().addDocumentListener(new DocumentListener(){
     public void changedUpdate(DocumentEvent e){ change(-page); }
     public void insertUpdate(DocumentEvent e){ changedUpdate(e); }
     public void removeUpdate(DocumentEvent e){ changedUpdate(e); }
   });
 }

 private static JPanel pair(Component main,Component right){
   var p=new JPanel(new BorderLayout(4,0));
   p.setOpaque(false);
   p.add(main);
   p.add(right,EAST);
   return p;
 }

 private static JPanel line(Component... cells){
   var p=new JPanel(new GridLayout(1,0,3,0));
   for(var c : cells) p.add(c);
   return p;
 }

 private static void describe(AbstractButton button,String title){
   button.setToolTipText(title);
   button.getAccessibleContext().setAccessibleName(title);
 }

 private static JButton button(String label,Runnable task){
   var b=new JButton(label);
   b.setMargin(new Insets(3,5,3,5));
   b.addActionListener(event -> task.run());
   return b;
 }

 void offerModes(Runnable share,Runnable view){
   modes=line(button("Sharing",share),button("Viewer only",() ->{
     if(SharingNotice.Prompt.viewerOnly().show(this,"Viewer only")) view.run();
   }));
   filters.add(modes,SOUTH);
 }

 @Override public void onActivate(){
   active=true;
   refresh();
 }
 @Override public void onDeactivate(){ active=false; older.stop(); generation++; }
 void close(){ closed=true; onDeactivate(); io.shutdown(); }
 void playbackUnavailable(){ status.setText("Playback unavailable"); }
 void ownDeathSaved(){ if(active) reload(); }

 private<T>CompletableFuture<T>submit(Callable<T>work){
   var future=new CompletableFuture<T>();
   try{
     io.execute(() ->{
       try{
         T value=work.call();
         SwingUtilities.invokeLater(() -> future.complete(value));
       } catch(Exception failure){
         SwingUtilities.invokeLater(() -> future.completeExceptionally(failure));
       }
     });
   } catch(RejectedExecutionException full){
     future.completeExceptionally(full);
   }
   return future;
 }

 private void reload(){
   submit(() -> store.list(System.currentTimeMillis())).whenComplete((entries,error) ->{
     if(closed) return;
     if(error!=null){ status.setText("Cannot list saved replays"); return; }
     saved.clear();
     for(Entry e : entries) saved.put(e.id,e);
     localChanged();
   });
 }

 void viewed(UUID id){
   if(id==null) return;
   seen.add(id);
   submit(() ->{ store.mark(id,".seen",true); return null; });
   localChanged();
 }

 void received(Death d){
   if(d.fromRelay && engine.inbox.allowed(d,d.filterTotal)){
     submit(() -> store.save(d)).thenAccept(e ->{
       var old=saved.put(e.id,e);
       if(old!=null){
         e.star=old.star;
         e.seen=old.seen;
       }
       localChanged();
     });
   }
 }

 private void refresh(){
   refreshArchive();
   reload();
 }

 void refreshArchive(){
   generation++;
   older.stop();
   archive.clear();
   cursor=null;
   account=engine.account();
   page=0;
   loading=failed=false;
   rows.scrollRectToVisible(new Rectangle(0,0,1,1));
   if(active && engine.archive()!=null) fetch();
   localChanged();
 }

 private void fetch(){
   var source=engine.archive();
   if(source==null || loading) return;
   loading=true;
   int request=generation;
   source.listing((Order)sort.getSelectedItem(),cursor).thenCompose(batch ->{
     var checks=new ArrayList<CompletableFuture<Boolean>>();
     for(var e : batch.entries) checks.add(engine.acceptsDeath(e));
     return CompletableFuture.allOf(checks.toArray(new CompletableFuture<?>[0])).thenApply(done ->{
       var passed=new ArrayList<ReplayArchiveClient.Entry>();
       for(int i=0; i<checks.size(); i++) if(checks.get(i).join()) passed.add(batch.entries.get(i));
       return new ReplayArchiveClient.Page(passed,batch.next);
     });
   }).whenCompleteAsync((batch,error) ->{
     if(request!=generation || engine.archive()!=source || account!=engine.account()) return;
     loading=false;
     failed=error!=null;
     cursor=failed ? null : batch.next;
     if(!failed) for(var e : batch.entries) archive.put(e.id,e);
     localChanged();
   },SwingUtilities::invokeLater);
 }

 private void change(int step){
   page=Math.max(0,page+step);
   localChanged();
   rows.scrollRectToVisible(new Rectangle(0,0,1,1));
 }

 void localChanged(){
   if(!active || closed) return;
   if(account!=engine.account()){ refreshArchive(); return; }
   older.stop();
   mode.setText(engine.uploadMode());
   boolean online=engine.archive()!=null,shared=recent.isSelected(),starred=stars.isSelected();
   if(modes!=null) modes.setVisible(!online);
   sorting.setVisible(shared && online);
   boolean ranked=sorting.isVisible() && sort.getSelectedItem()!=Order.NEWEST;
   String query=RecentDeaths.playerKey(search.getText());
   var all=new LinkedHashMap<UUID,Identity>();
   long now=System.currentTimeMillis();
   for(Entry e : saved.values()){
     if(starred ? !e.star : local.isSelected() ? e.fromRelay : !e.fromRelay || e.receivedAt+ReplayNames.WEEK_MS<=now) continue;
     if(!e.fromRelay || engine.inbox.allowed(e,e.total)) all.put(e.id,e);
   }
   if(!starred) for(Death d : engine.visibleDeaths())
     if(shared ? d.delivery!=UNCONFIRMED && d.delivery!=RecentDeaths.Delivery.LOCAL : !d.fromRelay) all.putIfAbsent(d.id,d);
   var list=new ArrayList<Identity>();
   if(shared) for(var e : archive.values()){
     if(e.expiresAt()<=now || !engine.inbox.allowed(e,e.total)) continue;
     var item=all.putIfAbsent(e.id,e);
     if(ranked) list.add(item==null ? e : item);
   }
   if(!ranked){
     list.addAll(all.values());
     list.sort(Comparator.comparingLong((Identity e) -> e.receivedAt).reversed());
   }
   list.removeIf(e -> engine.inbox.removed(e.id) || !e.player.contains(query));
   int count=list.size();
   boolean more=shared &&(cursor!=null || loading);
   if(!more) page=Math.min(page,(count-1)/SIZE);
   int end=(page+1)*SIZE;
   if(more && count<=end && !loading) older.restart();
   rows.removeAll();
   for(int i=page*SIZE; i<Math.min(count,end); i++) row(list.get(i));
   prev.setEnabled(page>0);
   next.setEnabled(count>end);
   number.setText("Page "+(page+1));
   boolean one=count==1 && !more;
   String unit=query.isEmpty() ? one ? " replay" : " replays" : one ? " match" : " matches";
   if(shared && failed) status.setText("Archive unavailable");
   else if(count>0) status.setText(count+(more ? "+" : "")+unit);
   else if(more) status.setText(query.isEmpty() ? "Loading..." : "Searching...");
   else status.setText(!query.isEmpty() ? "No matches" : starred ? "No starred replays" : "No deaths yet");
   rows.revalidate();
   rows.repaint();
 }

 private void row(Identity item){
   var id=item.id;
   var e=saved.get(id);
   var death=item instanceof Death ?(Death)item : null;
   boolean watched=seen.contains(id) || e!=null && e.seen,starred=e!=null && e.star;
   var name=new JLabel(item.displayName+(item.pk ? " · PK" : ""));
   name.putClientProperty("html.disable",true);
   name.setToolTipText(name.getText());
   name.setForeground(watched ? Color.WHITE : new Color(0xffe6af));
   var watch=button(watched ? "Replay" : "▶ Play",() ->{
     if(e!=null) engine.playFavorite(store,e);
     else if(death!=null) engine.playHistoryDeath(death);
     else download(id,false);
   });
   watch.getAccessibleContext().setAccessibleName((watched ? "Replay " : "Play ")+name.getText());
   var font=watch.getFont().deriveFont(Font.BOLD,watch.getFont().getSize2D()+1);
   watch.setFont(font);
   watch.setBackground(watched ? new Color(0x515151) : GOLD);
   watch.setForeground(watched ? Color.WHITE : new Color(0x23180d));
   watch.setPreferredSize(new Dimension(watch.getFontMetrics(font).stringWidth("Replay")+16,30));
   var star=button(starred ? "★" : "☆",() ->{
     if(e==null && death==null) download(id,true);
     else star(id,e==null ? death : null,!starred);
   });
   star.setForeground(starred ? GOLD : Color.LIGHT_GRAY);
   describe(star,(starred ? "Unstar " : "Star ")+item.displayName);
   String timestamp=String.format(Locale.ENGLISH,"%1$td %1$tb %1$tR",item.receivedAt);
   String clock=timestamp.substring(7),detail=timestamp;
   var meta=archive.get(id);
   if(e!=null ? e.delivery==UNCONFIRMED : death!=null && death.delivery==UNCONFIRMED)
     detail="Unconfirmed";
   else if(e!=null && !e.fromRelay) detail=clock+" · "+e.delivery.name().toLowerCase(Locale.ROOT);
   else if(recent.isSelected() && meta!=null){
     if(sort.getSelectedItem()==Order.TOTAL) detail=meta.total>0 ? "Total "+meta.total : "Total unknown";
     if(sort.getSelectedItem()==Order.BANK) detail=meta.bank>=0 ? LocalBankValue.amount(meta.bank)+" gp" : "Bank unknown";
   }
   var time=new JLabel(detail);
   time.setToolTipText(timestamp+(e==null ? "" : e.fromRelay ? " · Saved" : " · "+e.delivery));
   if(time.getPreferredSize().width>86 &&(detail.equals(timestamp) || detail.startsWith(clock))) time.setText(clock);
   time.setForeground(Color.LIGHT_GRAY);
   var details=new JPanel(new GridLayout(2,1));
   details.setOpaque(false);
   details.add(name);
   details.add(time);
   var box=pair(details,pair(watch,star));
   box.setOpaque(true);
   box.setBackground(watched ? ColorScheme.DARKER_GRAY_COLOR : UNSEEN);
   box.setBorder(createCompoundBorder(createMatteBorder(0,0,1,0,getBackground()),
       createEmptyBorder(5,5,5,5)));
   if(e!=null && engine.canShare(e)) box.add(button("Share",() -> share(e)),SOUTH);
   else if(death!=null && engine.canRetry(death))
     box.add(button("Retry",() -> engine.retry(id)),SOUTH);
   rows.add(box);
 }

 private void share(Entry e){
   var offer=engine.offerShare(e);
   if(offer==null) return;
   String notice=text("public")+text(offer.sharingEnabled ? "camera" : "private")
       +(offer.sharingEnabled && !e.pk ? "Includes recorded bank value if available." : "")
       +text("retention")+(offer.sharingEnabled ? "" : text("later"));
   offer.answer(JOptionPane.showOptionDialog(this,notice,"Share replay for "+e.displayName+"?",
       JOptionPane.DEFAULT_OPTION,JOptionPane.WARNING_MESSAGE,null,new String[]{"Share","Cancel"},"Cancel")==0);
   localChanged();
 }

 private void star(UUID id,Death d,boolean on){
   submit(() ->{
     if(d!=null) store.save(d);
     store.mark(id,".star",on);
     return id;
   }).whenComplete((done,error) ->{
     if(error==null) reload();
     else status.setText("Cannot save replay");
   });
 }

 private void download(UUID id,boolean star){
   var e=archive.get(id);
   var source=engine.archive();
   if(source==null || e==null) return;
   int request=generation;
   status.setText("Downloading...");
   source.download(e,engine::lowOnMemory).whenCompleteAsync((d,error) ->{
     if(request!=generation || account!=engine.account() || engine.archive()!=source) return;
     if(error!=null){ status.setText("Download failed"); return; }
     if(!engine.inbox.allowed(d,d.filterTotal)) return;
     e.select(d);
     if(star) star(id,d,true);
     else { received(d); engine.playHistoryDeath(d); }
   },SwingUtilities::invokeLater);
 }

 void findPerspective(ReplayEngine.ArchiveLookup lookup){
   Entry other=null;
   for(var e : saved.values()){
     if(!e.fromRelay || engine.inbox.removed(e.id) || !ReplayPair.possible(lookup.base,e)) continue;
     if(other!=null) return;
     other=e;
   }
   if(other!=null){
     Entry candidate=other;
     submit(() -> lookup.current() ? candidate.replay(store) : null).thenAccept(d ->{
       if(d!=null && lookup.current()) lookup.found(d);
     });
   } else lookup.searchArchive();
 }
}
