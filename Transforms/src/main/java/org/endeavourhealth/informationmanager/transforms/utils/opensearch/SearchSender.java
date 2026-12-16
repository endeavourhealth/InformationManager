package org.endeavourhealth.informationmanager.transforms.utils.opensearch;

import java.io.IOException;

public class SearchSender {
  public static void main(String[] argv) throws IOException, InterruptedException {
    new OpenSearchSender().execute();
  }
}
