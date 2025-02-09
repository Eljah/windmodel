/**
 * Copyright (c) 2010, nkliuyueming@gmail.com. All rights reserved.
 * 
 * 
 */
package edu.uta.futureye.io;

import edu.uta.futureye.core.Element;
import edu.uta.futureye.core.Mesh;
import edu.uta.futureye.core.Node;
import edu.uta.futureye.util.container.ElementList;
import edu.uta.futureye.util.container.NodeList;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;

/**
 * Read .grd file generated from Gridgen
 * 
 * @author yuemingl
 *
 */
public class MeshReader2 {
	
	Mesh mesh = new Mesh();
	String file = null;
	
	public boolean debug = false;
	
	public MeshReader2(String fileName) {
		this.file = fileName;
	}
	
	public Mesh read2DMesh() {
		FileInputStream in;
		try {
			in = new FileInputStream(file);

			InputStreamReader reader = new InputStreamReader(in,"UTF-8");
			BufferedReader br = new BufferedReader(reader);
	
			String str = null;
			int nNode = 0;
			int nElement = 0;
			mesh.clearAll();
			while((str = br.readLine()) != null){
				if(debug)
					System.out.println(str);
				if(str.startsWith("#")) continue;
				String[] line = str.split("(\\s)+");
				if(nNode == 0) {
					nNode = Integer.valueOf(line[0]);
					nElement = Integer.valueOf(line[1]);
				} else {
					if(mesh.getNodeList().size() < nNode) {
						int index = Integer.valueOf(line[0]);
						double x = Double.valueOf(line[1]);
						double y = Double.valueOf(line[2]);
						Node node = new Node(index, x, y);
						mesh.addNode(node);
					} else if(mesh.getElementList().size() < nElement) {
						String type = line[2];
						if(type.equalsIgnoreCase("tri")) {
							NodeList list = new NodeList();
							list.add(mesh.getNodeList().at(Integer.valueOf(line[3])));
							list.add(mesh.getNodeList().at(Integer.valueOf(line[4])));
							list.add(mesh.getNodeList().at(Integer.valueOf(line[5])));
							Element ele = new Element(list);
							mesh.addElement(ele);
						} else if(type.equalsIgnoreCase("quad")) {
							NodeList list = new NodeList();
							list.add(mesh.getNodeList().at(Integer.valueOf(line[3])));
							list.add(mesh.getNodeList().at(Integer.valueOf(line[4])));
							list.add(mesh.getNodeList().at(Integer.valueOf(line[5])));
							list.add(mesh.getNodeList().at(Integer.valueOf(line[6])));
							Element ele = new Element(list);
							mesh.addElement(ele);
						}
					}
				}
			}
			br.close();
			in.close();

			ElementList nEList = mesh.getElementList();
			int nE = nEList.size();
			for(int i=1;i<=nE;i++) {
				Element e = nEList.at(i);
				e.adjustVerticeToCounterClockwise();
			}
			return mesh;
		
		} catch (Exception e) {
			e.printStackTrace();
		}
		return null;
	}

	public Mesh read3DMesh() {
		mesh.clearAll(); // Очистка узлов перед загрузкой нового .grd
		FileInputStream in;
		try {
			in = new FileInputStream(file);
			InputStreamReader reader = new InputStreamReader(in, "UTF-8");
			BufferedReader br = new BufferedReader(reader);

			String line;
			while ((line = br.readLine()) != null) {
				// Парсим узлы из файла
				if (line.startsWith("NODE")) {
					Node node = parseNode(line);
					mesh.addNode(node);
				}
			}

			br.close();
			reader.close();
			in.close();
		} catch (IOException e) {
			e.printStackTrace();
		}
		return mesh;
	}
	
	public NodeList getNodeList() {
		return mesh.getNodeList();
	}
	
	public ElementList getElementList() {
		return mesh.getElementList();
	}
	
	public static void main(String[] args) {
		//MeshReader r1 = new MeshReader("mixed.grd");
		MeshReader2 r1 = new MeshReader2("block1.grd");
		//Mesh m = r1.read2DMesh();
		Mesh m = r1.read3DMesh();
		System.out.println("nodes read: "+m.getNodeList().size());
		System.out.println("elements read: "+m.getElementList().size());
	}

	// Метод для парсинга узла из строки .grd файла
	private Node parseNode(String line) {
		String[] parts = line.split("\\s+");
		int index = Integer.parseInt(parts[1]);
		double x = Double.parseDouble(parts[2]);
		double y = Double.parseDouble(parts[3]);
		double z = Double.parseDouble(parts[4]);
		return new Node(index, x, y, z);
	}
}
