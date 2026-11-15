package com.yuzhi.dts.platform.service.modeling;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
public class F3PolicyBaselineProbe {
 public static void main(String[] args) {
  var listener=new SummaryGeneratingListener();var launcher=LauncherFactory.create();
  launcher.registerTestExecutionListeners(listener);
  launcher.execute(LauncherDiscoveryRequestBuilder.request().selectors(DiscoverySelectors.selectClass("com.yuzhi.dts.platform.service.modeling.ModelImplementationInputPolicyTest")).build());
  var summary=listener.getSummary();System.out.println("BASELINE_TESTS="+summary.getTestsFoundCount()+" FAILED="+summary.getTestsFailedCount());
  if(summary.getTestsFailedCount()!=6)throw new AssertionError("Unexpected baseline failure count");
 }
}
