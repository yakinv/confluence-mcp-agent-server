package org.example;

public class ConfluenceConnectionSmokeTest {

    public static void main(String[] args) {
        try {
            ConfluenceClient client = new ConfluenceClient();

            System.out.println("=== TEST 1: GET PAGE ===");
            client.getPage("917507");
            System.out.println("Page request succeeded.");

            System.out.println("\n=== TEST 2: SEARCH PAGES ===");
            client.searchPages("Шаблон для ИИ");
            System.out.println("Search request succeeded.");

            System.out.println("\n=== ALL TESTS PASSED ===");

        } catch (Exception e) {
            System.err.println("=== TEST FAILED ===");
            System.err.println(e.getMessage());
            e.printStackTrace();
        }
    }
}