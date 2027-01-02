package se.sandr.killcam;

import java.awt.*;
import javax.swing.*;
import static javax.swing.JOptionPane.*;
import net.runelite.client.util.LinkBrowser;

final class SharingNotice{
private static final String GUIDE="https://github.com/Dextiz/hcw-killcam#how-it-works";
private static final String INTRO="<html><body style='width: 312px'>";
private static final String END="</body></html>";
private static final java.util.ResourceBundle TEXT=KillCamPlugin.table("notices.properties");

static String text(String key){ return TEXT.getString(key);}

private SharingNotice(){}

static void news(Component owner){
 var pane=new JOptionPane(INTRO+text("news21")+END,PLAIN_MESSAGE,DEFAULT_OPTION,null,new String[]{"Got it"},"Got it");
 var dialog=pane.createDialog(owner,"What's new in HC Kill Cam 2.1");
 dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
 dialog.setModal(false);
 pane.addPropertyChangeListener(VALUE_PROPERTY,e->dialog.dispose());
 dialog.setVisible(true);
}

static String acceptanceKey(boolean live){
 return live?"sceneSharing300Accepted":"localRecording200Accepted";
}

private static JButton action(String title,int background,int foreground){
 var button=new JButton(title);
 button.setOpaque(true); button.setBackground(new Color(background));
 button.setForeground(new Color(foreground));
 button.setFont(button.getFont().deriveFont(Font.BOLD,16f));
 button.setMargin(new Insets(9,8,9,8));
 button.setAlignmentX(Component.CENTER_ALIGNMENT);
 button.setMaximumSize(new Dimension(Integer.MAX_VALUE,button.getPreferredSize().height));
 return button;
}

static final class Prompt{
 final JOptionPane pane;
 private final JButton cancel;
 final JPanel footer=new JPanel(new GridLayout(1,0,8,0));

 Prompt(boolean initial,boolean live){
   this(content(initial,live),0xe8b863,0x23180d,initial,!live?"Enable local test"
      :initial?"Accept sharing and start viewing":"Accept sharing");
 }

 static Prompt viewerOnly(){
   return new Prompt(new Object[]{INTRO+text("viewer")+END},0xd2d2d2,0x202020,false,"Viewer only");
 }

 private Prompt(Object[] message,int background,int foreground,boolean initial,String title){
   pane=new JOptionPane(message,INFORMATION_MESSAGE,DEFAULT_OPTION,null,new Object[0],null);
   var accept=action(title,background,foreground);
   accept.setDefaultCapable(false);
   accept.addActionListener(event->pane.setValue(OK_OPTION));
   footer.setBorder(BorderFactory.createEmptyBorder(0,12,12,12));
   footer.add(accept);
   cancel=initial?null:action("Cancel",0x356683,0xffffff);
   if(cancel!=null){
     cancel.addActionListener(event->pane.setValue(CANCEL_OPTION));
     footer.add(cancel);
   }
 }

 boolean show(Component owner,String title){
   JDialog dialog=pane.createDialog(owner,title);
   try{
     dialog.getContentPane().add(footer,BorderLayout.SOUTH);
     dialog.getRootPane().setDefaultButton(cancel); dialog.pack();
     dialog.setLocationRelativeTo(owner); dialog.setVisible(true);
     return Integer.valueOf(OK_OPTION).equals(pane.getValue());
   } finally{
     dialog.dispose();
   }
 }
}

private static Object[] content(boolean initial,boolean live){
 String summary=text(live?"sharing":"local");
 if(initial&&live) summary+=text("first");

 var more=new JLabel(INTRO+text("details")+END);
 more.setBorder(BorderFactory.createEmptyBorder(6,6,6,6));
 var details=new JScrollPane(more,JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
 details.setPreferredSize(new Dimension(more.getPreferredSize().width+24,174));
 details.getVerticalScrollBar().setUnitIncrement(16);
 details.setVisible(false);

 var links=new JPanel(new FlowLayout(FlowLayout.LEADING,0,0));
 links.setOpaque(false);
 links.setBorder(BorderFactory.createEmptyBorder(8,0,0,0));
 if(live){
   var expand=new JToggleButton("What's shared?");
   expand.addActionListener(event->{
     boolean open=expand.isSelected();
     details.setVisible(open);
     if(open) details.getVerticalScrollBar().setValue(0);
     expand.setText(open?"Hide details":"What's shared?");
     for(Container parent=more.getParent();parent!=null&&!(parent instanceof Window);
         parent=parent.getParent()) parent.invalidate();
     Window window=SwingUtilities.getWindowAncestor(links);
     if(window instanceof JDialog){
       window.pack(); window.setLocationRelativeTo(window.getOwner());
     }
   });
   links.add(expand); links.add(Box.createHorizontalStrut(6));
 }
 var learn=new JButton("Learn how it works");
 learn.addActionListener(event->LinkBrowser.browse(GUIDE));
 links.add(learn);
 return new Object[]{INTRO+summary+END,links,details};
}
}
