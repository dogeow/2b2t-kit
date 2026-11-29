package dev.twob2tkit.automation;
import java.util.List;
/** Bottom-up source conversion; 0 is a transient source, 1 is an upward bubble. */
final class ProjectedBubblePolicy {
 private ProjectedBubblePolicy(){}
 static int outletLength(int height){return switch(height){case 7->7;case 9->1;case 15->5;default->0;};}
 static boolean stage(List<Integer> states,int index,boolean before){
  if(states==null||outletLength(states.size())==0||index<0||index>=states.size())return false;
  for(int i=0;i<states.size();i++){
   Integer v=states.get(i);if(v==null)return false;
   if(i<index?v!=1:i>index?v!=-1:before?v!=-1:v!=0&&v!=1)return false;
  }return true;
 }
 static boolean exclusive(boolean place,boolean... other){if(!place)return false;for(boolean v:other)if(v)return false;return true;}
 static int outletDx(int index){if(index<1||index>7)throw new IllegalArgumentException("Outlet index1..7 required");return -Math.min(index,6);}
 static int outletDz(int index){if(index<1||index>7)throw new IllegalArgumentException("Outlet index1..7 required");return index==7?-1:0;}
 static int outletDx(int height,int index){
  if(index<1||index>outletLength(height))throw new IllegalArgumentException("Outlet step outside supported column");
  return switch(height){case 9->0;case 15->-Math.min(index,4);default->outletDx(index);};
 }
 static int outletDz(int height,int index){
  if(index<1||index>outletLength(height))throw new IllegalArgumentException("Outlet step outside supported column");
  return switch(height){case 9->1;case 15->index==5?1:0;default->outletDz(index);};
 }
}
