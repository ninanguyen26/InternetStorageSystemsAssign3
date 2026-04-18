/**
 * CIS4930 Internet Storage Systems - Programming Assignment #3
 * Server: multi-threaded server that handles multiple clients concurrently.
 *         On each "SEND" command, receives a batch of file names from the
 *         client and streams those BMP files back.
 *
 * to compile: javac server.java
 * to run:     java server [port_number]
 */

import java.net.*;
import java.io.*;

public class server {

    // Folder where all 10 BMP files are stored on the server.
    private static final String FILE_DIRECTORY = "./server_files/";

    public static void main(String[] args) {
        if (args.length != 1) {
            System.out.println("Usage: java server [port_number]");
            return;
        }

        int port;
        try {
            port = Integer.parseInt(args[0]);
        } catch (NumberFormatException e) {
            System.out.println("Invalid port number: " + args[0]);
            return;
        }

        ServerSocket serverSocket = null;
        try {
            serverSocket = new ServerSocket(port);
            System.out.println("Server started on port " + port);
            System.out.println("Serving files from: "
                    + new File(FILE_DIRECTORY).getAbsolutePath());
            System.out.println("Waiting for clients...\n");

            // Accept clients indefinitely; each client gets its own thread.
            while (true) {
                Socket clientSocket = serverSocket.accept();
                System.out.println("[Server] New client connected: "
                        + clientSocket.getInetAddress());
                Thread handler = new Thread(new ClientHandler(clientSocket));
                handler.setDaemon(true); // thread exits when main exits
                handler.start();
            }

        } catch (IOException e) {
            System.out.println("Server error: " + e.getMessage());
        } finally {
            try { if (serverSocket != null) serverSocket.close(); }
            catch (IOException e) { /* ignore */ }
        }
    }

    // ClientHandler – runs in its own thread for every connected client.
    static class ClientHandler implements Runnable {

        private final Socket          socket;
        private DataInputStream       dataIn;
        private DataOutputStream      dataOut;
        private String                clientId; // for logging

        ClientHandler(Socket socket) {
            this.socket   = socket;
            this.clientId = socket.getInetAddress() + ":" + socket.getPort();
        }

        @Override
        public void run() {
            try {
                dataIn  = new DataInputStream(socket.getInputStream());
                dataOut = new DataOutputStream(socket.getOutputStream());

                // Greet the client.
                dataOut.writeUTF("Hello!");
                dataOut.flush();

                // Main command loop.
                while (true) {
                    try {
                        String command = dataIn.readUTF();
                        System.out.println("[" + clientId + "] Command: " + command);

                        if (command.equalsIgnoreCase("bye")) {
                            // Graceful shutdown for this client.
                            dataOut.writeUTF("disconnected");
                            dataOut.flush();
                            System.out.println("[" + clientId + "] Disconnected gracefully.");
                            break;

                        } else if (command.equalsIgnoreCase("SEND")) {
                            // Read how many files are in this batch, then their names.
                            int batchSize = dataIn.readInt();
                            System.out.println("[" + clientId + "] Batch size: " + batchSize);

                            for (int i = 0; i < batchSize; i++) {
                                String fileName = dataIn.readUTF();
                                sendFile(fileName);
                            }

                        } else {
                            // Unknown command.
                            dataOut.writeUTF("Please type a different command");
                            dataOut.flush();
                            System.out.println("[" + clientId
                                    + "] Unknown command – sent error message.");
                        }

                    } catch (EOFException e) {
                        System.out.println("[" + clientId + "] Client disconnected unexpectedly.");
                        break;
                    } catch (IOException e) {
                        System.out.println("[" + clientId + "] IO error: " + e.getMessage());
                        break;
                    }
                }

            } catch (IOException e) {
                System.out.println("[" + clientId + "] Handler setup error: " + e.getMessage());
            } finally {
                closeAll();
            }
        }

        /**
         * Sends a single file to the client.
         * Protocol (for one file):
         *   Server → "FILE_FOUND" (UTF), fileName (UTF), fileSize (long), raw bytes
         *   Server → "FILE_ERROR" (UTF), errorMessage (UTF)   [on failure]
         */
        private void sendFile(String fileName) throws IOException {
            // Block path-traversal attempts.
            if (fileName.contains("/") || fileName.contains("\\") || fileName.contains("..")) {
                dataOut.writeUTF("FILE_ERROR");
                dataOut.writeUTF("Invalid file name: " + fileName);
                dataOut.flush();
                System.out.println("[" + clientId + "]  -> Rejected (path traversal): " + fileName);
                return;
            }

            File file = new File(FILE_DIRECTORY + fileName);

            if (!file.exists() || !file.isFile()) {
                dataOut.writeUTF("FILE_ERROR");
                dataOut.writeUTF("File not found: " + fileName);
                dataOut.flush();
                System.out.println("[" + clientId + "]  -> File not found: "
                        + file.getAbsolutePath());
                return;
            }

            // File found – send header then bytes.
            dataOut.writeUTF("FILE_FOUND");
            dataOut.writeUTF(fileName);
            dataOut.writeLong(file.length());

            System.out.println("[" + clientId + "]  -> Sending: " + file.getName()
                    + " (" + file.length() + " bytes)");

            try (FileInputStream fis = new FileInputStream(file)) {
                byte[] buffer = new byte[4096];
                int    bytesRead;
                while ((bytesRead = fis.read(buffer)) != -1) {
                    dataOut.write(buffer, 0, bytesRead);
                }
            }
            dataOut.flush();
            System.out.println("[" + clientId + "]  -> Transfer complete: " + file.getName());
        }

        private void closeAll() {
            try { if (dataIn  != null) dataIn.close();  } catch (IOException e) { /* ignore */ }
            try { if (dataOut != null) dataOut.close(); } catch (IOException e) { /* ignore */ }
            try { if (socket  != null) socket.close();  } catch (IOException e) { /* ignore */ }
        }
    }
}
