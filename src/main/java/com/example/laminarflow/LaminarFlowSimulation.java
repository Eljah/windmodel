package com.example.laminarflow;

import edu.uta.futureye.algebra.intf.Vector;
import edu.uta.futureye.algebra.solver.Solver;
import edu.uta.futureye.core.Mesh;
import edu.uta.futureye.core.Node;
import edu.uta.futureye.core.NodeType;
import edu.uta.futureye.io.MeshReader2;
import edu.uta.futureye.io.MeshWriter;
import edu.uta.futureye.lib.weakform.WeakFormNavierStokes3D;
import edu.uta.futureye.lib.assembler.AssemblerVector;
import edu.uta.futureye.util.container.NodeList;

import edu.uta.futureye.lib.element.FETrilinearHexahedron;
import edu.uta.futureye.core.Element;
import edu.uta.futureye.core.intf.WeakFormOld;
import edu.uta.futureye.algebra.intf.SparseMatrix;
import edu.uta.futureye.lib.shapefun.SFTrilinearLocal3D;


import java.util.ArrayList;
import java.util.Arrays;

public class LaminarFlowSimulation {
    public static void main(String[] args) {
        // Загрузка готовой сетки из файла
        MeshReader2 reader = new MeshReader2("grids/benchmark_cylinder3_3D.grd");
        Mesh mesh = reader.read3DMesh();

        // Обновление свойств сетки в цилиндрической области
        applyCylinderBoundaryConditions(mesh);

        // Проверка, есть ли элементы в сетке
        if (mesh.getElementList().size() == 0) {
            System.err.println("Ошибка: Сетка не содержит элементов!");
            return;
        }

        // Определение уравнений Навье-Стокса
        WeakFormNavierStokes3D nsEquations = new WeakFormNavierStokes3D();

        // Назначаем конечный элемент для каждого элемента сетки
        FETrilinearHexahedron fe = new FETrilinearHexahedron();
        fe.initDOFIndexGenerator(mesh);

        // Дополнительная инициализация varNames для SFTrilinearLocal3D
        SFTrilinearLocal3D sfTest = new SFTrilinearLocal3D(1, 1.0);
        sfTest.setVarNames(new ArrayList<>(Arrays.asList("r", "s", "t")));

        for (Element elem : mesh.getElementList()) {
            fe.assignTo(elem);
        }

        // Создание сборщика системы уравнений с указанием типа конечного элемента
        AssemblerVector assembler = new AssemblerVector(mesh, (WeakFormOld) nsEquations, fe);
        assembler.assemble();

        // Решение системы уравнений
        Solver solver = new Solver();
        SparseMatrix matrix = assembler.getStiffnessMatrix();
        Vector rhs = assembler.getLoadVector();
        Vector solution = solver.solveCG(matrix, rhs, rhs.copy());

        // Запись результатов в файл
        MeshWriter writer = new MeshWriter(mesh);
        writer.writeTechplot("velocity.plt", solution);
    }

    private static void applyCylinderBoundaryConditions(Mesh mesh) {
        double cubeSize = 4.0;
        double cylinderRadius = 0.5;
        double cylinderHeight = 1.0;

        for (Element elem : mesh.getElementList()) {
            NodeList nodes = elem.nodes;
            boolean insideCylinder = false;

            for (int i = 1; i <= nodes.size(); i++) {
                Node node = nodes.at(i);
                double x = node.coord(1);
                double y = node.coord(2);
                double z = node.coord(3);

                if ((Math.pow(x - cubeSize / 2, 2) + Math.pow(y - cubeSize / 2, 2) < Math.pow(cylinderRadius, 2)) && (z < cylinderHeight)) {
                    insideCylinder = true;
                    break;
                }
            }

            if (insideCylinder) {
                // Присваиваем узлам внутри цилиндра тип "Дирихле", чтобы задать граничные условия (скорость = 0)
                for (int i = 1; i <= nodes.size(); i++) {
                    Node node = nodes.at(i);
                    node.setNodeType(NodeType.Dirichlet);
                }
            }
        }
    }
}
