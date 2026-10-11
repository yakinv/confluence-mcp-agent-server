package org.example;

public class ConfluenceConnectionTest {

    public static void main(String[] args) {
        try {
            ConfluenceClient client = new ConfluenceClient();

            System.out.println("=== TEST 1: GET PAGE ===");
            String pageJson = client.getPage("917507");
            System.out.println(pageJson);

            System.out.println("\n=== TEST 2: SEARCH PAGES ===");
            String searchJson = client.searchPages("Шаблон для ИИ");
            System.out.println(searchJson);

            System.out.println("\n=== ALL TESTS PASSED ===");

        } catch (Exception e) {
            System.err.println("=== TEST FAILED ===");
            System.err.println(e.getMessage());
            e.printStackTrace();
        }
    }
}